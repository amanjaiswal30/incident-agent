#!/usr/bin/env python3
"""Checks the free model in an Ollama on this machine, outside Docker. The answer may be wrong; the connection must work.

Needs a running Ollama, infra/ollama.py and the stack without a key. --stopped checks the messages without Ollama.
"""
import json
import sys
import urllib.request

import run
import stack

ALERT = {"status": "firing", "labels": {"alertname": "LocalModelCheck"}, "annotations": {}}


def model_state() -> dict:
    return next((s for s in stack.request("GET", f"{stack.AGENT}/api/sources") if s["source"] == "The model"), {})


def main() -> int:
    if "--stopped" in sys.argv:
        failed = run.finish(run.start({"alert": ALERT}, "SINGLE_PROMPT", True), 60)
        assert failed["status"] == "FAILED" and "Ollama doesn't answer" in failed["failure"] and "infra/ollama.py" in failed["failure"], failed
        assert stack.wait_for("the notice about the model", lambda: model_state().get("downSince"), 90)
        print("ok: without Ollama the investigation says what to do")
        return 0
    stack.wait_for("the model to be ready", lambda: model_state() and not model_state()["downSince"], 120)
    result = run.finish(run.start({"alert": ALERT}, "SINGLE_PROMPT", True), 1200)
    assert result["model"].endswith("-32k") and result["inputTokens"] > 0 and result["costUsd"] == 0, result
    with urllib.request.urlopen("http://localhost:11434/api/ps", timeout=10) as response:
        loaded = json.load(response)["models"]
    assert [m["context_length"] for m in loaded if m["name"] == result["model"]] == [32768], loaded
    print(f"ok: {result['model']} on this machine answered, with room for 32,768 tokens; {result['inputTokens']} were sent")
    return 0


if __name__ == "__main__":
    sys.exit(main())
