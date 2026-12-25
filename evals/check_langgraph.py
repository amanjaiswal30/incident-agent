#!/usr/bin/env python3
"""Checks langgraph-agent next to agent-service: both are scored on one case, and a crash in the middle of a run.

Needs the stack with the stand-in model: docker compose --profile langgraph up -d --build
How it handles alerts, approvals, rounds, paging and outages is checked by the same scripts as for agent-service, with
infra/compose.langgraph.yml.
"""
import re
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

import run
import stack


def ok(text: str) -> None:
    print(f"ok: {text}", flush=True)


def get(path: str):
    return stack.request("GET", stack.LANGGRAPH + path)


def text(url: str, **headers) -> tuple:
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=20) as response:
        return response.read().decode(), response.headers


def check_page() -> None:
    assert "check_diagnosis -.-> propose" in text(f"{stack.LANGGRAPH}/graph")[0]
    ok("the graph draws itself")
    assert "Incident agent" in text(f"{stack.LANGGRAPH}/")[0] and get("/ui-settings")["name"] == "LangGraph version"
    for port, allowed in ((8083, True), (8085, True), (9999, False)):
        origin = f"http://localhost:{port}"
        try:
            given = text(f"{stack.GATEWAY}/api/kill-switch", Origin=origin)[1].get("Access-Control-Allow-Origin")
        except urllib.error.HTTPError:
            given = None
        assert (given == origin) == allowed, (origin, given)
    ok("it has the same page, and both pages may ask the gateway")


def check_comparison() -> None:
    result = subprocess.run([sys.executable, str(Path(__file__).with_name("run.py")), "--cases", "poison_message", "--strategies",
                             "AGENT", "LANGGRAPH", "--repeat", "1", "--out", "/tmp/langgraph-results"], capture_output=True, text=True, timeout=600)
    print(result.stdout, result.stderr)
    assert result.returncode == 0 and "poison_message: AGENT 1/1, LANGGRAPH 1/1" in result.stdout
    assert re.search(r"\| Root cause correct \| 1/1 \(100%\) \| 1/1 \(100%\) \|", result.stdout)
    for address in (stack.AGENT, stack.LANGGRAPH):
        report = stack.request("GET", f"{address}/api/evaluations")[0]
        assert report["finished"] == report["correct"] == report["settings"]["planned"] == 1, report
    ok("both agents are scored on the same recorded case, each on its own page")

    def calls(address: str) -> list:
        done = stack.request("GET", f"{address}/api/investigations?evaluations=true")[0]
        steps = stack.request("GET", f"{address}/api/investigations/{done['id']}/steps")
        return [(s["kind"], s["name"], s["request"] if s["kind"] == "TOOL_CALL" else "") for s in steps]
    assert calls(stack.AGENT) == calls(stack.LANGGRAPH), (calls(stack.AGENT), calls(stack.LANGGRAPH))
    ok("with the same model, both take exactly the same steps")


def check_unknown() -> None:
    """The stand-in only knows one fault by name. So it must fail as soon as that name isn't on the list, for both agents alike."""
    result = subprocess.run([sys.executable, str(Path(__file__).with_name("run.py")), "--unknown", "--cases", "poison_message", "redis_cannot_save",
                             "--strategies", "AGENT", "LANGGRAPH", "--repeat", "1", "--out", "/tmp/langgraph-results"], capture_output=True, text=True, timeout=900)
    print(result.stdout, result.stderr)
    assert result.returncode == 0
    for line in ("poison_message: AGENT 1/1, LANGGRAPH 1/1", "poison_message, not in the runbook: AGENT 1/1, LANGGRAPH 1/1",
                 "poison_message, not on the list: AGENT 0/1, LANGGRAPH 0/1", "redis_cannot_save: AGENT 0/1, LANGGRAPH 0/1"):
        assert line in result.stdout, line
    table = "| Metric | Known | Not in the runbook | Not on the list | Completely new |"
    assert result.stdout.count(table) == 2 and result.stdout.count("| Said it doesn't know | 0/1 (0%) | 0/1 (0%) | 1/1 (100%) | 1/1 (100%) |") == 2
    for address in (stack.AGENT, stack.LANGGRAPH):
        report = stack.request("GET", f"{address}/api/evaluations")[0]
        assert report["finished"] == report["settings"]["planned"] == 4, report
        rows = stack.request("GET", f"{address}/api/evaluations/{report['id']}")
        assert [(r["score"]["level"], r["score"]["fix"]) for r in rows] == [
            ("known", "right"), ("gap", "right"), ("unlisted", "missed"), ("new", "missed")], rows
        versions = {r["promptVersion"].partition("+")[2] for r in stack.request("GET", f"{address}/api/investigations?evaluations=true")[:4]}
        assert versions == {"", "runbook-gap", "unlisted"}, versions
    ok("a cause can be hidden from the runbook and from the list, and both agents handle it in the same way")


def check_crash() -> None:
    """Killed while the model thinks. Nothing that was finished before may happen again."""
    stack.compose("pause", "fake-model")
    try:
        alert = {"status": "firing", "labels": {"alertname": "ConsumerLagHigh"}, "annotations": {}}
        run_id = stack.request("POST", f"{stack.LANGGRAPH}/api/evaluations", {"alert": alert, "strategy": "AGENT"})["investigations"][0]

        def tools() -> list:
            return [s["evidenceId"] for s in get(f"/api/investigations/{run_id}/steps") if s["kind"] == "TOOL_CALL"]
        stack.wait_for("the first checks", lambda: len(tools()) == 2, 60, every=0.5)
        subprocess.run(["sleep", "3"], check=True)
        stack.compose("--profile", "langgraph", "kill", "langgraph-agent")
    finally:
        stack.compose("unpause", "fake-model")
    stack.compose("--profile", "langgraph", "up", "-d", "langgraph-agent")
    stack.wait_for("langgraph-agent", lambda: get("/api/model"), 60)
    run.finish(run_id, 180, "LANGGRAPH")
    steps = get(f"/api/investigations/{run_id}/steps")
    again = next(s for s in steps if s["kind"] == "RESTARTED")
    assert "It goes on with: model" in again["response"], again
    assert tools()[:3] == ["E1", "E2", "E3"], tools()
    assert len([s for s in steps if s["kind"] == "SOURCE_CHECK"]) == 1, "it started from the beginning"
    ok("killed while the model was thinking, it went on with that step and repeated nothing else")


def main() -> int:
    stack.wait_for("both agents", lambda: get("/api/model") and stack.request("GET", f"{stack.AGENT}/api/model"), 180)
    stack.wait_for("the gateway", lambda: stack.request("GET", f"{stack.GATEWAY}/api/kill-switch"), 120)
    check_page()
    check_comparison()
    check_unknown()
    check_crash()
    return 0


if __name__ == "__main__":
    sys.exit(main())
