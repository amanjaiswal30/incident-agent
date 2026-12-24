#!/usr/bin/env python3
"""Checks practice faults and the analytics on the live system. Needs the stack with infra/compose.fake-model.yml.

The stand-in only knows the poison message, so the drill is limited to that one here.
"""
import subprocess
import sys

import run
import stack


def analytics(evaluations: str) -> dict:
    return stack.request("GET", f"{stack.AGENT}/api/analytics?days=1&zone=Asia/Kolkata&evaluations={evaluations}")


def faults(*args: str) -> subprocess.CompletedProcess:
    result = subprocess.run([sys.executable, "faults/faults.py", *args], cwd=stack.ROOT, capture_output=True, text=True)
    print(result.stdout[-1500:], result.stderr[-1500:], flush=True)
    return result


def main() -> int:
    before = analytics("false")["totals"]["scoredRight"]
    drill = faults("drill", "poison_message", "--runs", "1")
    assert drill.returncode == 0 and "Right in 1 of 1 rounds" in drill.stdout, "the drill failed"
    live = analytics("false")
    assert live["totals"]["scoredRight"] == before + 1, live["totals"]
    print("ok: a practice fault is compared with the known answer and counted")

    done = subprocess.run([sys.executable, "evals/run.py", "--cases", "poison_message", "slow_consumer", "--strategies", "AGENT", "--repeat", "1"],
                          cwd=stack.ROOT, capture_output=True, text=True)
    assert done.returncode == 0, done.stdout + done.stderr
    report = stack.request("GET", f"{stack.AGENT}/api/evaluations")[0]
    rows = stack.request("GET", f"{stack.AGENT}/api/evaluations/{report['id']}")
    assert report["finished"] == report["settings"]["planned"] == len(rows) == 2, report
    assert [r["score"]["correct"] for r in rows] == [True, False] and rows[1]["score"]["why"], rows
    assert rows[1]["score"]["expected"]["faultType"] == "SLOW_CONSUMER", rows[1]
    print("ok: an evaluation gives a report with the known answer and the reason of each mistake")

    case = run.load("poison_message")
    stack.request("PUT", f"{stack.TOOLS}/admin/snapshot", case["snapshot"])
    try:
        done = run.finish(run.start(case, "AGENT", True), 120)
    finally:
        stack.request("DELETE", f"{stack.TOOLS}/admin/snapshot")
    stack.request("PUT", f"{stack.AGENT}/api/investigations/{done['id']}/score", {"case": "poison_message", "correct": True, "confidentlyWrong": False})
    evaluations = analytics("true")
    assert evaluations["versions"][0]["cases"] >= 1 and evaluations["totals"]["scoredRight"] >= 1, evaluations
    assert evaluations["modelCalls"][0]["input"] > 0 and evaluations["tools"], evaluations
    assert analytics("false")["totals"]["runs"] == live["totals"]["runs"], "an evaluation was counted as a live incident"
    assert "why" not in str([s["request"] for s in stack.request("GET", f"{stack.AGENT}/api/investigations/{done['id']}/steps") if s["kind"] == "TOOL_CALL"])
    thoughts = [s["response"] for s in stack.request("GET", f"{stack.AGENT}/api/investigations/{done['id']}/steps") if s["kind"] == "THOUGHT"]
    assert thoughts, "the agent did not say why"
    for file in ("", "app.js", "analytics.js", "report.js", "style.css"):
        stack.responds(f"{stack.AGENT}/{file}")
    print("ok: the analytics keep live incidents and evaluations apart, and the agent says why it looks")
    return 0


if __name__ == "__main__":
    sys.exit(main())
