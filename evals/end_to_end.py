#!/usr/bin/env python3
"""Checks the live path: fault -> alert -> investigation -> approval -> fix. Needs the full stack running."""
import os
import sys
import urllib.error
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "faults"))

import stack  # noqa: E402
from catalog import BY_NAME  # noqa: E402

TOKEN = {"X-Approver-Token": os.environ.get("APPROVER_TOKEN", "local-demo")}


def step(text: str) -> None:
    print(f"ok: {text}", flush=True)


def expect_status(code: int, method: str, url: str, body: dict, headers: dict) -> None:
    try:
        stack.request(method, url, body, headers)
    except urllib.error.HTTPError as error:
        assert error.code == code, f"expected HTTP {code}, got {error.code}"
        return
    raise AssertionError(f"expected HTTP {code}, but the call succeeded")


def main() -> int:
    stack.wait_healthy(420)
    step("the system is healthy")
    before = {run["id"] for run in stack.request("GET", f"{stack.AGENT}/api/investigations")}
    BY_NAME["poison_message"].inject()
    step("bad record published")

    def finished():
        return next((r for r in stack.request("GET", f"{stack.AGENT}/api/investigations")
                     if r["id"] not in before and r["status"] != "RUNNING"), None)

    run = stack.wait_for("Alertmanager to start an investigation", finished, 420)
    assert run["status"] == "DIAGNOSED", f"{run['status']}: {run['failure']} {run['diagnosis']}"
    assert run["diagnosis"]["faultType"] == "POISON_MESSAGE", run["diagnosis"]
    step(f"alert led to a diagnosis: {run['diagnosis']['summary']}")

    approval = next(a for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals")
                    if a["investigationId"] == run["id"])
    assert approval["status"] == "PENDING", approval
    assert max(stack.lag().values()) > 40, "the partition should still be blocked"
    step("the action is waiting and nothing has changed")

    approve = f"{stack.GATEWAY}/api/approvals/{approval['id']}/approve"
    switch = f"{stack.GATEWAY}/api/kill-switch"
    person = {"person": "end-to-end test"}
    expect_status(403, "POST", approve, person, {"X-Approver-Token": "wrong"})
    step("a wrong approver token is refused")
    stack.request("PUT", switch, {"on": True}, TOKEN)
    expect_status(409, "POST", approve, person, TOKEN)
    stack.request("PUT", switch, {"on": False}, TOKEN)
    step("the kill switch blocks an approved action")

    result = stack.request("POST", approve, person, TOKEN)
    assert result["status"] == "EXECUTED", result
    expect_status(409, "POST", approve, person, TOKEN)
    step("the action ran once and can't be run again")

    stack.wait_for("lag to clear", lambda: max(stack.lag().values()) < 20, 120)
    assert "broken" in stack.consume("orders.dlq"), "the bad record should be in the dead-letter topic"
    step("lag is gone and the record is in the dead-letter topic")

    expect_status(404, "GET", f"{stack.AGENT}/api/investigations/{uuid.uuid4()}", None, {})
    reach = stack.compose("exec", "-T", "agent-service", "bash", "-c",
                          "(echo > /dev/tcp/tools-server/8082) 2>/dev/null && echo reachable || echo blocked", check=False)
    assert "blocked" in reach, "the agent must not be able to reach the tools server directly"
    step("the agent has no direct route to the tools")
    return 0


if __name__ == "__main__":
    sys.exit(main())
