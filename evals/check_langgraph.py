#!/usr/bin/env python3
"""Checks langgraph-agent against the real gateway: evaluation, permission, a crash in the middle, approval and fix.

Needs the stack with the stand-in model: docker compose --profile langgraph up -d --build
"""
import os
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "faults"))

import stack  # noqa: E402
from catalog import BY_NAME  # noqa: E402

TOKEN = {"X-Approver-Token": os.environ.get("APPROVER_TOKEN", "local-demo")}


def ok(text: str) -> None:
    print(f"ok: {text}", flush=True)


def get(path: str):
    return stack.request("GET", stack.LANGGRAPH + path)


def until(run_id: str, *status: str, timeout: float = 120) -> dict:
    def probe():
        run = get(f"/api/investigations/{run_id}")
        return run if run["status"] in status and (run["status"] == "WAITING" or run["finishedAt"]) else None
    return stack.wait_for(f"the run to be {' or '.join(status)}", probe, timeout, every=0.5)


def restart(kill: bool = False, **env: str) -> None:
    if kill:
        stack.compose("kill", "langgraph-agent")  # No chance to tidy up, as in a power cut.
    os.environ.update(env)
    stack.compose("--profile", "langgraph", "up", "-d", "langgraph-agent")
    stack.wait_for("langgraph-agent", lambda: get("/health"), 60, every=0.5)


def approve(run_id: str, tool: str) -> None:
    approval = next(a for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals")
                    if a["investigationId"] == run_id and a["tool"] == tool and a["status"] == "PENDING")
    stack.request("POST", f"{stack.GATEWAY}/api/approvals/{approval['id']}/approve", {"person": "CI"}, TOKEN)


def alert() -> dict:
    return {"status": "firing", "labels": {"alertname": "ConsumerLagHigh"}, "annotations": {"summary": "Orders wait"}}


def main() -> int:
    stack.wait_for("langgraph-agent", lambda: get("/health"), 120)
    assert "check_diagnosis -.-> conclude" in get_text("/graph")
    ok("the graph draws itself")

    result = subprocess.run([sys.executable, str(HERE / "run.py"), "--cases", "poison_message", "control_low_threshold",
                             "--strategies", "AGENT", "LANGGRAPH", "--repeat", "1", "--out", "/tmp/langgraph-results"],
                            capture_output=True, text=True, timeout=600)
    print(result.stdout, result.stderr)
    assert result.returncode == 0 and re.search(r"poison_message: AGENT 1/1, LANGGRAPH 1/1", result.stdout)
    assert re.search(r"\| Root cause correct \| 1/1 \(100%\) \| 1/1 \(100%\) \|", result.stdout)
    ok("both agents are scored on the same recorded case")

    restart(FAKE_LANGGRAPH_URL="http://llm.outside.test:8099/v1")
    run_id = stack.request("POST", f"{stack.LANGGRAPH}/api/evaluations", {"alert": alert()})["investigations"][0]
    assert until(run_id, "WAITING")["inputTokens"] == 0
    ok("nothing is sent to a model outside before a person agrees")
    restart(kill=True)
    assert get(f"/api/investigations/{run_id}")["status"] == "WAITING"
    approve(run_id, "use_outside_model")
    until(run_id, "DIAGNOSED", "INSUFFICIENT_EVIDENCE", "NO_FAULT")
    ok("it was killed while it waited, and went on after the approval")
    restart(FAKE_LANGGRAPH_URL="http://fake-model:8099/v1")

    stack.wait_healthy(420)
    BY_NAME["poison_message"].inject()
    stack.wait_for("the alert", lambda: any(a["labels"]["alertname"] == "ConsumerLagHigh" for a in stack.firing_alerts()), 300)
    run_id = stack.request("POST", f"{stack.LANGGRAPH}/api/alerts", {"alerts": [alert()]})["investigations"][0]
    run = until(run_id, "WAITING")
    assert run["diagnosis"]["faultType"] == "POISON_MESSAGE" and run["nextNodes"] == ["propose"], run
    ok("a live fault is found, and the action waits at the gateway")
    approve(run_id, "skip_to_dlq")
    run = until(run_id, "DIAGNOSED", timeout=300)
    assert run["followUp"] == "RESOLVED", run
    ok("after the approval the bad record is skipped and the alert clears")
    return 0


def get_text(path: str) -> str:
    with urllib.request.urlopen(stack.LANGGRAPH + path, timeout=20) as response:
        return response.read().decode()


if __name__ == "__main__":
    sys.exit(main())
