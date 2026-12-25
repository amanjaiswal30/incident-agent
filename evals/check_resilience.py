#!/usr/bin/env python3
"""Checks what happens when things go wrong: a dead worker, a full budget, a restart, a source that doesn't answer, a
changed config file.

Needs the stack with infra/compose.fake-model.yml.
"""
import json
import sys
import urllib.error
import uuid
from pathlib import Path

import run
import stack

ALERT = {"status": "firing", "labels": {"alertname": "ResilienceCheck"}, "annotations": {}}


def insert(status: str, attempts: int) -> str:
    """A run whose worker died: marked as running, with a lease that is over."""
    run_id = str(uuid.uuid4())
    stack.sql(f"""INSERT INTO investigation (id, alert, alert_key, strategy, status, model, prompt_version, attempts,
                  leased_by, lease_until, options) VALUES ('{run_id}', '{json.dumps(ALERT)}', '{run_id}', 'AGENT', '{status}', 'm',
                  'v', {attempts}, 'a-dead-copy', now() - interval '1 minute',
                  '{{"useKnowledge": true, "useLessons": false, "proposeActions": false}}')""")
    return run_id


def find(run_id: str) -> dict:
    return stack.request("GET", f"{stack.AGENT}/api/investigations/{run_id}")


def check_lost_worker() -> None:
    again = run.finish(insert("RUNNING", 1), 90)
    assert again["status"] not in ("FAILED", "RUNNING"), again
    steps = stack.request("GET", f"{stack.AGENT}/api/investigations/{again['id']}/steps")
    assert steps[0]["kind"] == "RESTARTED", steps[0]
    given_up = run.finish(insert("RUNNING", 2), 90)
    assert given_up["status"] == "FAILED" and "every attempt" in given_up["failure"], given_up
    print("ok: a run whose worker died is tried again, and ends after the last attempt")


def check_budget() -> None:
    expensive = insert("RUNNING", 2)
    run.finish(expensive, 90)
    stack.sql(f"UPDATE investigation SET cost_usd = 1000 WHERE id = '{expensive}'")
    declined = run.finish(run.start({"alert": ALERT}, "AGENT", True), 60)
    assert declined["status"] == "DECLINED" and "budget" in declined["failure"] and declined["inputTokens"] == 0, declined
    stack.sql(f"UPDATE investigation SET cost_usd = 0 WHERE id = '{expensive}'")
    assert run.finish(run.start({"alert": ALERT}, "AGENT", True), 60)["status"] != "DECLINED"
    print("ok: over the daily budget nothing is started, and no model is called")


def check_kill_switch_survives() -> None:
    token = {"X-Approver-Token": "local-demo"}
    switch = f"{stack.GATEWAY}/api/kill-switch"
    stack.request("PUT", switch, {"on": True, "person": "test"}, token)
    stack.compose("restart", "postgres", "gateway")
    try:
        stack.wait_for("the gateway", lambda: stack.request("GET", switch) is not None, 120)
        assert stack.request("GET", switch)["on"] is True, "the kill switch turned itself off"
    finally:
        stack.request("PUT", switch, {"on": False, "person": "test"}, token)
    print("ok: the kill switch stays on when the gateway and the database restart")


def check_stuck_action() -> None:
    run_id = str(uuid.uuid4())
    stack.sql(f"""INSERT INTO approval (id, investigation_id, tool, args, args_hash, status, expires_at, decided_at)
                  VALUES ('{run_id}', '{run_id}', 'restart_service', '{{}}', 'x', 'APPROVED', now(), now() - interval '1 hour')""")
    stack.wait_for("the stuck action", lambda: stack.sql(f"SELECT status FROM approval WHERE id = '{run_id}'").strip() == "UNKNOWN", 60)
    print("ok: an approved action without a result is reported as unknown")


def check_config_file() -> None:
    """A changed value is used after a restart, and a mistyped name stops the service with a clear message."""
    file = Path(stack.ROOT) / "agent-service" / "config" / "agent.yml"
    original = file.read_text()
    try:
        file.write_text(original.replace("max-tool-calls: 15", "max-tool-calls: 3"))
        restart_agent()
        limited = run.finish(run.start({"alert": ALERT}, "AGENT", True), 60)
        assert limited["toolCalls"] == 3, limited
        version = limited["promptVersion"]
        file.write_text(original.replace("max-tool-calls: 15", "max-tol-calls: 15"))
        stack.compose("restart", "agent-service")
        stack.wait_for("the error message", lambda: "max-tol-calls" in stack.compose(
            "logs", "--since", "60s", "agent-service"), 90)
    finally:
        file.write_text(original)
        restart_agent()
    assert run.finish(run.start({"alert": ALERT}, "AGENT", True), 60)["promptVersion"] != version
    print("ok: a changed config file is used after a restart, and a mistyped setting is named")


def restart_agent() -> None:
    stack.compose("restart", "agent-service")
    stack.wait_for("the agent", lambda: stack.request("GET", f"{stack.AGENT}/api/model"), 120)


def check_metrics() -> None:
    stack.wait_for("the agent's metrics in Prometheus",
                   lambda: stack.query("sum(investigation_finished_total)") and stack.query("sum(gateway_tool_calls_total)"), 60)
    print("ok: Prometheus collects the agent's own metrics")


def alert_run() -> dict:
    """A real alert, not an evaluation, so that the on-call team is told as well."""
    alert = {"status": "firing", "labels": {"alertname": "OrderThroughputLow", "check": str(uuid.uuid4())}, "annotations": {}}
    run_id = stack.request("POST", f"{stack.AGENT}/api/alerts", {"alerts": [alert]})["investigations"][0]
    return run.finish(run_id, 180)


def on_call_message(run_id: str) -> str:
    return next(json.loads(a["args"])["message"] for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals")
                if a["investigationId"] == run_id and a["tool"] == "page_team")


def down_sources() -> list:
    return [s["source"] for s in stack.request("GET", f"{stack.AGENT}/api/sources") if s["downSince"]]


def notices(title: str) -> list:
    """What the on-call team was told, newest first."""
    return [json.loads(a["args"])["message"] for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals")
            if a["tool"] == "page_team" and a["status"] == "EXECUTED" and json.loads(a["args"])["title"] == title]


def check_prometheus_down() -> None:
    stack.wait_for("every source to answer", lambda: not down_sources(), 120)
    told, told_again = len(notices("Not working: Prometheus")), len(notices("Works again: Prometheus"))
    stack.compose("stop", "prometheus")
    try:
        # No alert and no investigation: the agent has to notice this by itself.
        stack.wait_for("the notice about Prometheus", lambda: len(notices("Not working: Prometheus")) > told, 180)
        assert down_sources() == ["Prometheus"], down_sources()
        result = alert_run()
        checks = stack.request("GET", f"{stack.AGENT}/api/investigations/{result['id']}/checks")
        verifying = insert("RUNNING", 2)
        run.finish(verifying, 90)
        stack.sql(f"""UPDATE investigation SET follow_up = 'VERIFYING', follow_up_at = now() - interval '1 hour', alert_key = id::text,
                      diagnosis = '{{"status": "DIAGNOSED", "proposedAction": {{"tool": "restart_service", "service": "order-api"}}}}'
                      WHERE id = '{verifying}'""")
        stack.wait_for("the fix check to end", lambda: find(verifying)["followUp"] == "NOT_VERIFIED", 90)
    finally:
        stack.compose("start", "prometheus")
    stack.wait_for("the notice that it works again", lambda: len(notices("Works again: Prometheus")) > told_again, 180)
    assert len(notices("Not working: Prometheus")) == told + 1, "one outage must be announced once"
    assert result["degraded"] == "Prometheus", result
    steps = stack.request("GET", f"{stack.AGENT}/api/investigations/{result['id']}/steps")
    assert (steps[0]["kind"], steps[0]["name"]) == ("SOURCE_CHECK", "DEGRADED"), steps[0]
    assert result["status"] == "INSUFFICIENT_EVIDENCE" and result["diagnosis"]["notChecked"] == ["Prometheus"], result
    asked = [c["source"] for c in checks["checks"]]
    answered = {c["source"]: c["answered"] for c in checks["checks"]}
    assert "Prometheus" not in asked, "a source that is known to be down must not be asked"
    assert answered["Logs"] and answered["Change history"], answered
    assert "Could not check, no answer: Prometheus" in on_call_message(result["id"])
    print("ok: an outage is announced once without any alert, and again when it is over")
    print("ok: without Prometheus it is marked as degraded from the first step, uses the other sources, says what is missing and tells the on-call team")
    print("ok: without Prometheus, checking a fix ends as not verified instead of waiting forever")


def check_tools_server_down() -> None:
    stack.compose("stop", "tools-server")
    try:
        result = alert_run()
    finally:
        stack.compose("start", "tools-server")
    assert result["toolCalls"] == 0 and len(result["degraded"].split(", ")) == 6, result
    assert result["status"] == "INSUFFICIENT_EVIDENCE" and result["inputTokens"] == 0 and "No tool answered" in result["failure"], result
    stack.wait_for("the tools server", lambda: stack.responds(f"{stack.TOOLS}/actuator/health"), 120)
    again = alert_run()
    assert again["diagnosis"]["notChecked"] == [] and again["degraded"] is None, stack.request("GET", f"{stack.AGENT}/api/investigations/{again['id']}/steps")
    print("ok: without any tool no model is called, and after the restart everything works again")


def check_bad_requests() -> None:
    for path, body in (("alerts", {}), ("evaluations", {"strategy": "AGENT"})):
        try:
            stack.request("POST", f"{stack.AGENT}/api/{path}", body)
        except urllib.error.HTTPError as error:
            assert error.code == 400, f"{path}: HTTP {error.code}"
        else:
            raise AssertionError(f"{path} accepted {body}")
    print("ok: incomplete requests are refused, not crashed on")


def main() -> int:
    check_bad_requests()
    check_lost_worker()
    check_budget()
    check_stuck_action()
    check_metrics()
    stack.clear_logs()
    check_prometheus_down()
    check_tools_server_down()
    check_config_file()
    check_kill_switch_survives()
    return 0


if __name__ == "__main__":
    sys.exit(main())
