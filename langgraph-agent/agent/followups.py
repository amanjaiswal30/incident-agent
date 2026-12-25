"""What happens after an action was proposed: wait for the person, then see whether the alert really cleared.

This is the part outside the graph. It looks every few seconds at each open follow-up. When there is an outcome, it continues the
graph, which is waiting in `wait_for_decision` or `wait_for_alert`. No thread waits for a person.
"""
import logging

from langgraph.types import Command

from . import evidence
from .gateway import is_unavailable
from .settings import seconds

log = logging.getLogger(__name__)
DECIDED = {"ALREADY_EXECUTED": "VERIFYING", "ALREADY_REJECTED": "REJECTED", "ALREADY_EXPIRED": "EXPIRED", "ALREADY_FAILED": "FAILED",
           "ALREADY_UNKNOWN": "UNKNOWN"}


class FollowUps:
    def __init__(self, store, gateway, paging, rules: dict):
        self.store, self.gateway, self.paging = store, gateway, paging
        self.poll, self.max_rounds = seconds(rules["poll"]), rules["max-rounds"]
        self.stable_for, self.verify_for = seconds(rules["stable-for"]), seconds(rules["verify-for"])

    def check(self, graph) -> None:
        for row in self.store.open_follow_ups():
            outcome = self.outcome(row)
            if not outcome:
                continue
            config = {"configurable": {"thread_id": row["id"]}}
            if any(node.startswith("wait_for_") for node in graph.get_state(config).next):
                graph.invoke(Command(resume=outcome), config, durability="sync")
            else:  # Its checkpoint is gone, so the same is done without the graph.
                self.settle(row["id"], outcome)
                if outcome in ("NOT_RESOLVED", "NOT_VERIFIED"):
                    self.after_failure(row["id"], row["incident"], row["round"], row["alert"], row["diagnosis"], outcome)

    def continue_interrupted(self, graph) -> None:
        """After a start: a crash may have come between the outcome and what follows from it, such as the next round."""
        for run_id in self.store.recently_settled():
            config = {"configurable": {"thread_id": run_id}}
            snapshot = graph.get_state(config)
            if snapshot.next and not snapshot.interrupts:
                log.info("Investigation %s goes on with %s", run_id, ", ".join(snapshot.next))
                graph.invoke(None, config, durability="sync")

    def outcome(self, row: dict):
        """None while there is nothing new."""
        if row["state"] == "WAITING_FOR_APPROVAL":
            action = row["diagnosis"]["proposedAction"]
            # Asking for the same action again never runs it. The gateway returns its state.
            text, error = self.gateway.call(action["tool"], evidence.arguments(action), row["id"])
            if not error and text.split(" ")[0] in DECIDED:
                return DECIDED[text.split(" ")[0]]
        firing = self.firing(row["alert"])
        if firing is None:
            # Waiting forever would hide that nobody knows. It is no reason for another action either.
            return "NOT_VERIFIED" if row["state"] == "VERIFYING" and row["age"] > 2 * self.verify_for else None
        # One quiet moment proves little, for example while a service restarts.
        self.store.alert_is_clear(row["id"], not firing)
        if not firing:
            return ("RESOLVED" if row["state"] == "VERIFYING" else "CLEARED_ALONE") if (row["clear_for"] or 0) >= self.stable_for else None
        return "NOT_RESOLVED" if row["state"] == "VERIFYING" and row["age"] > self.verify_for else None

    def firing(self, alert: dict):
        """None if it can't be told."""
        text, error = self.gateway.call("check_alert", {"alert": alert["labels"].get("alertname", "unknown")})
        if error or is_unavailable(text):
            return None
        return True if "state=firing" in text else False if "state=clear" in text else None

    # --- used by the graph as well -----------------------------------------------------------------------------------

    def settle(self, run_id: str, outcome: str) -> None:
        self.store.follow_up(run_id, outcome)
        self.store.add_step(run_id, "FOLLOW_UP", outcome, None, "check_alert", self.explain(outcome))

    def after_failure(self, run_id: str, incident: str, number: int, alert: dict, diagnosis: dict, outcome: str) -> None:
        if outcome == "NOT_RESOLVED" and number < self.max_rounds:
            self.store.next_round(run_id)
            return
        reason = (f"{number} fixes were approved and none of them helped. The agent has stopped." if outcome == "NOT_RESOLVED" else
                  "A fix was approved and ran, but Prometheus doesn't answer, so the agent can't tell whether it helped.")
        self.store.add_step(run_id, "PAGE", self.paging.on_call, None, *self.paging.send(incident, alert, diagnosis, self.paging.on_call, reason))

    def explain(self, outcome: str) -> str:
        return {"VERIFYING": "The action ran. Checking whether the alert clears.",
                "RESOLVED": "The alert cleared after the action and stayed clear.",
                "NOT_RESOLVED": f"The alert is still firing {self.verify_for / 60:.0f} minutes after the action.",
                "NOT_VERIFIED": "Prometheus did not answer, so it is not known whether the action helped. Check by hand.",
                "CLEARED_ALONE": "The alert cleared before anyone approved the action.",
                "REJECTED": "A person rejected the action. The agent doesn't propose another one.",
                "EXPIRED": "Nobody decided in time.", "FAILED": "The action could not be run. The approval shows why.",
                "UNKNOWN": "It is not known whether the action ran. Check by hand."}[outcome]
