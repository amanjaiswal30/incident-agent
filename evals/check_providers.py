#!/usr/bin/env python3
"""Runs one recorded case in the Claude format, in the Gemini format, and with a model that counts as outside.

The stand-in model answers, so this proves that tools, results and limits survive each format. It says nothing
about how good a real model is. Needs the stack with infra/compose.fake-model.yml.
"""
import os
import sys
import time

import run
import stack

CASE = "poison_message"


def restart_agent(**settings) -> None:
    for name in ("FAKE_PROVIDER", "FAKE_BASE_URL"):
        os.environ.pop(name, None)
    os.environ.update(settings)
    stack.compose("up", "-d", "--no-deps", "agent-service")
    stack.wait_for("the agent", lambda: stack.responds(f"{stack.AGENT}/api/investigations"), 120)


def check_permission(case: dict) -> None:
    """With a model outside this machine, nothing may be read or sent before a person agrees."""
    restart_agent(FAKE_BASE_URL="http://llm.outside.test:8099/v1")
    token = {"X-Approver-Token": os.environ.get("APPROVER_TOKEN", "local-demo")}

    def waiting() -> tuple:
        run_id = run.start(case, "AGENT", True)
        approval = stack.wait_for("the permission request", lambda: next(
            (a for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals") if a["investigationId"] == run_id), None), 60)
        assert "llm.outside.test" in approval["args"], approval
        time.sleep(5)
        assert stack.request("GET", f"{stack.AGENT}/api/investigations/{run_id}")["status"] == "WAITING_FOR_PERMISSION"
        assert stack.request("GET", f"{stack.AGENT}/api/investigations/{run_id}/steps") == []
        return run_id, f"{stack.GATEWAY}/api/approvals/{approval['id']}"

    run_id, url = waiting()
    stack.request("POST", f"{url}/reject", {"person": "test"}, token)
    declined = run.finish(run_id, 60)
    assert declined["status"] == "DECLINED" and declined["toolCalls"] == 0, declined
    assert stack.request("GET", f"{stack.AGENT}/api/investigations/{run_id}/steps") == []
    run_id, url = waiting()
    stack.request("POST", f"{url}/approve", {"person": "test"}, token)
    assert run.finish(run_id, 120)["status"] == "DIAGNOSED"
    print("permission: ok, nothing was read or sent before a yes, or after a no")


def main() -> int:
    case = run.load(CASE)
    try:
        for provider in ("anthropic", "gemini"):
            restart_agent(FAKE_PROVIDER=provider, FAKE_BASE_URL="http://fake-model:8099")
            stack.request("PUT", f"{stack.TOOLS}/admin/snapshot", case["snapshot"])
            result = run.finish(run.start(case, "AGENT", True), 120)
            fault = (result["diagnosis"] or {}).get("faultType")
            if fault != case["label"]["faultType"] or not result["inputTokens"]:
                print(f"{provider}: FAILED {result['status']} {result['failure']} {result['diagnosis']}")
                return 1
            calls = result["inputTokens"] // 100
            expected = {"anthropic": (60 * (calls - 1), 90 + 30 * (calls - 1)), "gemini": (60 * calls, 0)}[provider]
            assert (result["cacheReadTokens"], result["cacheWriteTokens"]) == expected, f"{provider} cache: {result}"
            assert result["costUsd"] > 0, result
            print(f"{provider}: ok, {result['toolCalls']} tool calls, {result['cacheReadTokens']} of "
                  f"{result['inputTokens']} input tokens from the cache")
        check_permission(case)
    finally:
        stack.request("DELETE", f"{stack.TOOLS}/admin/snapshot")
        restart_agent()
    return 0


if __name__ == "__main__":
    sys.exit(main())
