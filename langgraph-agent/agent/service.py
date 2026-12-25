"""Runs the graph for each request, and continues runs that wait or were interrupted.

The addresses are a part of agent-service's API, so evals/run.py can use both agents in the same way.
"""
import hmac
import json
import logging
import sqlite3
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from langchain_openai import ChatOpenAI
from langgraph.checkpoint.sqlite import SqliteSaver
from langgraph.types import Command

from .gateway import Gateway, is_unavailable
from .graph import build
from .settings import Settings, env, seconds

log = logging.getLogger("langgraph-agent")
PORT, MAX_BODY = 8085, 1_000_000


def now() -> str:
    return datetime.now(timezone.utc).isoformat()


class Runs:
    """LangGraph's checkpointer keeps the state of every run. This adds a list of them, and starts and continues them."""

    def __init__(self, settings: Settings, gateway, llm):
        settings.data.mkdir(parents=True, exist_ok=True)
        # "check_same_thread" off: several workers share the connection. The checkpointer has a lock of its own.
        self.checkpoints = sqlite3.connect(settings.data / "checkpoints.db", check_same_thread=False)
        self.db = sqlite3.connect(settings.data / "runs.db", check_same_thread=False, isolation_level=None)
        self.db.execute("CREATE TABLE IF NOT EXISTS run (id TEXT PRIMARY KEY, input TEXT, started TEXT, finished TEXT, error TEXT)")
        self.lock = threading.Lock()
        self.settings, self.gateway = settings, gateway
        self.graph = build(settings, gateway, llm, SqliteSaver(self.checkpoints))
        self.workers = ThreadPoolExecutor(settings.agent["queue"]["workers"])
        self.active = set()

    def close(self) -> None:
        self.workers.shutdown()
        self.checkpoints.close()
        self.db.close()

    def sql(self, statement: str, *args) -> list:
        with self.lock:
            return self.db.execute(statement, args).fetchall()

    def config(self, run_id: str) -> dict:
        # One "thread" in LangGraph's words is one investigation. The default limit of steps is too low for 15 tool calls.
        return {"configurable": {"thread_id": run_id}, "recursion_limit": 200}

    def start(self, alert: dict, live: bool) -> str:
        run_id = str(uuid.uuid4())
        first = {"id": run_id, "alert": alert, "live": live}
        self.sql("INSERT INTO run (id, input, started) VALUES (?, ?, ?)", run_id, json.dumps(first), now())
        self.submit(run_id, first)
        return run_id

    def recover(self) -> int:
        """After a restart. `None` as input means: continue where the last checkpoint is."""
        open_runs = self.sql("SELECT id, input FROM run WHERE finished IS NULL")
        for run_id, first in open_runs:
            state = self.graph.get_state(self.config(run_id))
            if not state.values:
                self.submit(run_id, json.loads(first))
            elif not state.interrupts:
                self.submit(run_id, None)
        return len(open_runs)

    def submit(self, run_id: str, value) -> None:
        self.active.add(run_id)
        self.workers.submit(self.run, run_id, value)

    def run(self, run_id: str, value) -> None:
        try:
            self.graph.invoke(value, self.config(run_id))
            if not self.graph.get_state(self.config(run_id)).next:
                self.sql("UPDATE run SET finished = ? WHERE id = ?", now(), run_id)
        except Exception as error:
            log.exception("Investigation %s failed", run_id)
            self.sql("UPDATE run SET finished = ?, error = ? WHERE id = ?", now(), f"{type(error).__name__}: {error}"[:500], run_id)
        finally:
            self.active.discard(run_id)

    def check_waiting(self) -> None:
        """Continues runs whose question a person has answered. Asking the gateway again doesn't ask the person again."""
        for (run_id,) in self.sql("SELECT id FROM run WHERE finished IS NULL"):
            if run_id in self.active:
                continue
            waiting = self.graph.get_state(self.config(run_id)).interrupts
            if not waiting:
                continue
            question = waiting[0].value
            answer, _error = self.gateway.call(question["tool"], question["args"], run_id)
            if is_unavailable(answer) or answer.split(" ")[0] in ("PENDING_APPROVAL", "ALREADY_APPROVED"):
                continue
            if question["tool"] == "use_outside_model":  # Waiting for the permission is not a part of the work.
                self.sql("UPDATE run SET started = ? WHERE id = ?", now(), run_id)
            self.submit(run_id, Command(resume=answer))

    def find(self, run_id: str):
        rows = self.sql("SELECT started, finished, error FROM run WHERE id = ?", run_id)
        if not rows:
            return None
        started, finished, error = rows[0]
        state = self.graph.get_state(self.config(run_id))
        values, diagnosis = state.values, state.values.get("diagnosis")
        tokens = {name: values.get(name, 0) for name in ("input", "cached", "cache_write", "output")}
        status = ("FAILED" if error else "DECLINED" if values.get("declined") else diagnosis["status"] if diagnosis and finished
                  else "WAITING" if state.interrupts else "RUNNING")
        return {"id": run_id, "status": status, "alert": values.get("alert"), "diagnosis": diagnosis,
                "failure": error or values.get("failure"), "model": self.settings.model.name, "promptVersion": "langgraph",
                "toolCalls": len(values.get("results", {})), "inputTokens": tokens["input"], "cacheReadTokens": tokens["cached"],
                "cacheWriteTokens": tokens["cache_write"], "outputTokens": tokens["output"], "costUsd": self.settings.cost(tokens),
                "startedAt": started, "finishedAt": finished, "followUp": values.get("follow_up"),
                "degraded": ", ".join(values.get("down", [])) or None, "nextNodes": list(state.next)}

    def steps(self, run_id: str) -> list:
        return self.graph.get_state(self.config(run_id)).values.get("steps", [])

    def latest(self) -> list:
        return [self.find(run_id) for (run_id,) in self.sql("SELECT id FROM run ORDER BY started DESC LIMIT 20")]


class Api(BaseHTTPRequestHandler):
    runs: Runs
    token: str = ""

    def do_GET(self) -> None:
        if self.path == "/health":
            return self.reply(200, {"status": "UP"})
        if self.path == "/graph":
            return self.reply(200, self.runs.graph.get_graph().draw_mermaid())
        if not self.allowed():
            return None
        parts = self.path.strip("/").split("/")
        model = self.runs.settings.model
        if parts == ["api", "model"]:
            return self.reply(200, {"name": model.name, "host": model.host, "outside": model.outside})
        if parts == ["api", "investigations"]:
            return self.reply(200, self.runs.latest())
        if parts[:2] == ["api", "investigations"] and len(parts) in (3, 4):
            run = self.runs.find(parts[2])
            if run and len(parts) == 3:
                return self.reply(200, run)
            if run and parts[3] == "steps":
                return self.reply(200, self.runs.steps(parts[2]))
        return self.reply(404, {"message": "Not found"})

    def do_POST(self) -> None:
        if not self.allowed():
            return None
        try:
            length = int(self.headers.get("Content-Length") or 0)
            if length > MAX_BODY:
                return self.reply(413, {"message": "Too large"})
            body = json.loads(self.rfile.read(length))
            if self.path == "/api/evaluations":
                if not self.runs.settings.agent["evaluations-enabled"]:
                    return self.reply(404, {"message": "Evaluations are turned off"})
                return self.reply(202, {"investigations": [self.runs.start(checked(body["alert"]), live=False)]})
            if self.path == "/api/alerts":
                return self.reply(202, {"investigations": [self.runs.start(checked(alert), live=True) for alert in body["alerts"]
                                                           if alert.get("status") != "resolved"]})
        except (ValueError, KeyError, TypeError, AttributeError):
            return self.reply(400, {"message": "An alert with labels is required"})
        return self.reply(404, {"message": "Not found"})

    def allowed(self) -> bool:
        given = (self.headers.get("Authorization") or "").encode()
        if not self.token or hmac.compare_digest(given, f"Bearer {self.token}".encode()):
            return True
        self.reply(401, {"message": "Unauthorized"})
        return False

    def reply(self, status: int, content) -> None:
        text = isinstance(content, str)
        data = (content if text else json.dumps(content)).encode()
        self.send_response(status)
        self.send_header("Content-Type", "text/plain; charset=utf-8" if text else "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args) -> None:
        pass


def checked(alert: dict) -> dict:
    if not isinstance(alert["labels"], dict):
        raise TypeError("labels")
    return alert


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    for noisy in ("httpx", "httpx2", "mcp"):
        logging.getLogger(noisy).setLevel(logging.WARNING)
    settings = Settings.load()
    model = settings.model
    llm = ChatOpenAI(model=model.name, base_url=model.url, api_key=model.key, reasoning_effort=model.effort or None,
                     use_responses_api=False, timeout=seconds(env("LLM_TIMEOUT", "15m" if model.key == "not-needed" else "60s")))
    runs = Runs(settings, Gateway(settings.gateway_url, settings.gateway_token), llm)
    log.info("Using %s at %s. %d unfinished investigations are continued", model.name, model.host, runs.recover())

    def watch():
        while True:
            try:
                runs.check_waiting()
            except Exception:
                log.exception("Looking for answers failed and will be tried again")
            time.sleep(seconds(settings.agent["permission"]["poll"]))
    threading.Thread(target=watch, daemon=True).start()
    Api.runs, Api.token = runs, env("AGENT_API_TOKEN")
    ThreadingHTTPServer(("", PORT), Api).serve_forever()


if __name__ == "__main__":
    main()
