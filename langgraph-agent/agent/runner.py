"""Takes investigations from the queue and runs the graph for each. The queue is a database table, so a restart loses nothing.

`Desk` is what the graph talks to when something happens. `Runner` owns the threads.
"""
import logging
import threading
import time
import uuid

from langgraph.types import Command

from . import metrics, permission
from .followups import FollowUps
from .graph import build
from .paging import Paging
from .settings import Settings, seconds
from .sources import SourceWatch

log = logging.getLogger(__name__)


class QueueFull(Exception):
    pass


class Desk:
    """Passes on what happens in a run: to the database, where the web page finds it, and to the metrics."""

    def __init__(self, me: str, settings: Settings, store, paging, sources, follow_ups):
        self.me, self.settings, self.store = me, settings, store
        self.paging, self.watch, self.follow_ups = paging, sources, follow_ups

    def step(self, run_id: str, kind: str, name: str, evidence_id, request: str, response: str, ms: int) -> None:
        self.store.add_step(run_id, kind, name, evidence_id, request, response, ms)
        if kind in ("MODEL_CALL", "TOOL_CALL"):
            metrics.STEP.labels(kind, name).observe(ms / 1000)

    def used(self, run_id: str, tokens: dict) -> None:
        cost = self.settings.cost(tokens)
        self.store.add_usage(run_id, tokens, cost)
        for kind in ("input", "cached", "output"):
            metrics.TOKENS.labels(kind).inc(tokens[kind])
        if cost:
            metrics.COST.inc(cost)

    def degraded(self, run_id: str, down: list) -> None:
        self.store.degraded(run_id, down)

    def sources(self, report) -> None:
        self.watch.tell_now(report)

    def decline(self, run_id: str, reason: str) -> None:
        self.store.decline(run_id, reason)

    def finish(self, run_id: str, diagnosis: dict, failure, calls: int, follow_up) -> bool:
        if diagnosis.get("notChecked"):
            metrics.DEGRADED.inc()
        kept = self.store.finish(run_id, self.me, diagnosis, failure, calls, follow_up)
        if not kept:
            log.warning("Another copy took over investigation %s, so this result is dropped", run_id)
        return kept


def suffix(options: dict) -> str:
    """Added to the stored version, because a run with less help must not be averaged with the others."""
    return "" if not options.get("hiddenCause") else "+unlisted" if options.get("unlisted") else "+runbook-gap"


class Runner:
    def __init__(self, settings: Settings, store, gateway, llm, checkpointer):
        self.settings, self.store, self.gateway, self.checkpointer = settings, store, gateway, checkpointer
        self.me = "langgraph-" + str(uuid.uuid4())  # The name of this copy, stored with every run it owns.
        paging = Paging(settings.teams, gateway)
        self.follow_ups = FollowUps(store, gateway, paging, settings.agent["follow-up"])
        self.watch = SourceWatch(store, gateway, paging, settings.model, settings.agent["source-checks"]["notify-after"])
        self.graph = build(settings, gateway, llm, Desk(self.me, settings, store, paging, self.watch, self.follow_ups), checkpointer)
        self.queue = settings.agent["queue"]
        self.stopping, self.threads = threading.Event(), []

    def config(self, run_id: str) -> dict:
        # One "thread" in LangGraph's words is one investigation. Its usual limit of 25 steps is too low for 15 tool calls.
        return {"configurable": {"thread_id": run_id}, "recursion_limit": 200}

    # --- called by the web layer -------------------------------------------------------------------------------------

    def start(self, alert: dict, key: str, strategy: str, options: dict):
        """Only adds a row, so the caller gets an answer at once. None if this alert is being investigated already."""
        waiting = self.store.waiting()
        if waiting >= self.queue["max-waiting"]:
            raise QueueFull(f"{waiting} investigations are waiting already")
        run_id = str(uuid.uuid4())
        added = self.store.enqueue(run_id, alert, key, strategy, self.settings.model.name, self.settings.version + suffix(options), options,
                                   seconds(self.settings.agent["repeat-after"]))
        return run_id if added else None

    # --- one investigation -------------------------------------------------------------------------------------------

    def handle(self, job: dict) -> None:
        run_id, started, status = job["id"], time.monotonic(), "FAILED"
        try:
            if not self.may_run(job):
                return
            snapshot = self.graph.get_state(self.config(run_id))
            if not snapshot.next:
                value = self.first_state(job)
                going_on = ""
            else:
                # Continue where the last checkpoint is. A run that waited for its permission is continued with an answer.
                value = Command(resume=True) if snapshot.interrupts else None
                going_on = f" It goes on with: {', '.join(snapshot.next)}"
            if job["attempts"] > 1:
                self.store.add_step(run_id, "RESTARTED", f"attempt {job['attempts']}", response="The service stopped during the last attempt." + going_on)
            # "sync": the checkpoint is written before the next node starts, so a crash repeats one node at most.
            state = self.graph.invoke(value, self.config(run_id), durability="sync")
            if "permission" in self.graph.get_state(self.config(run_id)).next:
                self.store.put_back(self.me, "WAITING_FOR_PERMISSION", run_id)
                return
            status = "DECLINED" if state.get("declined") else state["diagnosis"]["status"]
            log.info("Investigation %s finished: %s %s", run_id, status, (state.get("diagnosis") or {}).get("faultType"))
        except Exception as error:
            if self.stopping.is_set():
                return  # stop() puts it back in the queue.
            log.exception("Investigation %s failed", run_id)
            self.store.fail(run_id, self.me, f"{type(error).__name__}: {error}"[:1000])
        self.count(job, status, time.monotonic() - started)

    def may_run(self, job: dict) -> bool:
        limit = self.settings.agent["daily-budget-usd"]
        if limit > 0 and self.store.spent_today() >= limit:
            self.store.decline(job["id"], f"The daily budget of ${limit} is used up")
            self.count(job, "DECLINED")
            return False
        # The graph asks for the permission when it starts. When it goes on after a restart, the service may use another model.
        snapshot = self.graph.get_state(self.config(job["id"]))
        if snapshot.next and permission.check(self.gateway, self.settings.model, job["id"])[0] != permission.YES:
            self.store.put_back(self.me, "WAITING_FOR_PERMISSION", job["id"])
            return False
        problem = self.settings.model.problem()
        if problem:
            self.store.fail(job["id"], self.me, problem)
            self.count(job, "FAILED")
            return False
        return True

    def first_state(self, job: dict) -> dict:
        """Everything the graph starts with, including what earlier incidents taught."""
        options, alert = job["options"], {"labels": {}, "annotations": {}, **job["alert"]}
        name, most, learn = alert["labels"].get("alertname", "unknown"), self.settings.agent["max-lessons"], options["useLessons"]
        settings = self.settings.hiding(options.get("hiddenCause"), options.get("unlisted") is True)
        book = settings.runbooks.get(name) if job["strategy"] == "AGENT" and options.get("useRunbook") is not False else None
        return {"id": job["id"], "incident": job["incident"], "round": job["round"], "alert": alert,
                "strategy": job["strategy"], "live": options["proposeActions"], "use_knowledge": options["useKnowledge"], "runbook": book,
                "unlisted": options.get("hiddenCause") if options.get("unlisted") else None,
                "known": self.store.known_causes(name, most) if learn else [], "mistakes": self.store.mistakes(name, most) if learn else [],
                "rounds": self.store.failed_rounds(job["incident"])}

    def count(self, job: dict, status: str, lasted: float | None = None) -> None:
        metrics.FINISHED.labels(job["strategy"], status).inc()
        if lasted is not None:
            metrics.DURATION.labels(job["strategy"], status).observe(lasted)

    # --- threads -----------------------------------------------------------------------------------------------------

    def begin(self) -> None:
        agent, lease = self.settings.agent, seconds(self.queue["lease"])
        metrics.WAITING.set_function(self.store.waiting)
        for _ in range(self.queue["workers"]):
            self.threads.append(threading.Thread(target=self.work, daemon=True))
        # One thread per task, so a slow gateway can't delay the lease.
        for name, every, task in (
                ("lease renewal", lease / 4, self.renew), ("permission check", seconds(agent["permission"]["poll"]), self.check_permissions),
                ("follow-up", self.follow_ups.poll, lambda: self.follow_ups.check(self.graph)),
                ("source check", seconds(agent["source-checks"]["every"]), self.watch.check), ("cleanup", 3600, self.delete_old)):
            self.threads.append(threading.Thread(target=self.repeat, args=(name, every, task), daemon=True))
        self.threads.append(threading.Thread(target=self.follow_ups.continue_interrupted, args=(self.graph,), daemon=True))
        for thread in self.threads:
            thread.start()

    def work(self) -> None:
        while not self.stopping.is_set():
            try:
                job = self.store.claim(self.me, seconds(self.queue["lease"]))
                if job:
                    self.handle(job)
                else:
                    self.stopping.wait(seconds(self.queue["poll"]))
            except Exception:
                log.exception("The queue can't be read. Trying again in 5 seconds")
                self.stopping.wait(5)

    def repeat(self, name: str, every: float, task) -> None:
        while not self.stopping.is_set():
            try:
                task()
            except Exception:
                log.exception("The %s failed and will be tried again", name)
            self.stopping.wait(every)

    def renew(self) -> None:
        self.store.renew(self.me, seconds(self.queue["lease"]))
        lost = self.store.recover(self.queue["max-attempts"])
        if lost:
            log.warning("%d investigations lost their worker and were queued again or ended", lost)

    def check_permissions(self) -> None:
        for run in self.store.waiting_for_permission():
            answer, reason = permission.check(self.gateway, self.settings.model, run["id"])
            if answer == permission.YES:
                self.store.permitted(run["id"])
            elif answer == permission.NO:
                self.store.decline(run["id"], reason)
            elif run["age"] > seconds(self.settings.agent["permission"]["max-wait"]):
                self.store.decline(run["id"], "Nobody gave permission in time")

    def delete_old(self) -> None:
        age = seconds(self.settings.agent["retention"])
        for run_id in self.store.delete_older_than(age) if age else []:
            self.checkpointer.delete_thread(run_id)

    def stop(self) -> None:
        """Lets running investigations finish for a while. The next start goes on with the rest, from their last checkpoints."""
        self.stopping.set()
        end = time.monotonic() + seconds(self.queue["shutdown-wait"])
        for thread in self.threads:
            thread.join(max(0, end - time.monotonic()))
        released = self.store.put_back(self.me)
        if released:
            log.info("%d unfinished investigations went back to the queue", released)
