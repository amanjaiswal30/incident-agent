#!/usr/bin/env python3
"""Runs one recorded case through the agent in the Claude format and then in the Gemini format.

The stand-in model answers, so this proves that tools, results and limits survive each format. It says nothing
about how good a real model is. Needs the stack with infra/compose.fake-model.yml.
"""
import os
import sys

import run
import stack

CASE = "poison_message"


def main() -> int:
    case = run.load(CASE)
    try:
        for provider in ("anthropic", "gemini"):
            os.environ.update(FAKE_PROVIDER=provider, FAKE_BASE_URL="http://fake-model:8099")
            stack.compose("up", "-d", "--no-deps", "agent-service")
            stack.wait_for("the agent", lambda: stack.responds(f"{stack.AGENT}/api/investigations"), 120)
            stack.request("PUT", f"{stack.TOOLS}/admin/snapshot", case["snapshot"])
            result = run.finish(run.start(case, "AGENT", True), 120)
            fault = (result["diagnosis"] or {}).get("faultType")
            if fault != case["label"]["faultType"] or not result["inputTokens"]:
                print(f"{provider}: FAILED {result['status']} {result['failure']} {result['diagnosis']}")
                return 1
            print(f"{provider}: ok, {result['toolCalls']} tool calls")
    finally:
        stack.request("DELETE", f"{stack.TOOLS}/admin/snapshot")
        for name in ("FAKE_PROVIDER", "FAKE_BASE_URL"):
            os.environ.pop(name, None)
        stack.compose("up", "-d", "--no-deps", "agent-service")
    return 0


if __name__ == "__main__":
    sys.exit(main())
