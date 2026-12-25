#!/usr/bin/env python3
"""Runs recorded cases through the agent and the two baselines, and writes a results table.

  run.py                             development cases, 3 runs each
  run.py --split heldout             held-out cases; do this once, after the prompts are final
  run.py --unknown                   known faults, the same ones with less and less help, and completely new ones
  run.py --no-knowledge              without runbook search
  run.py --no-runbook                the agent decides every step itself
  run.py --learn --strategies AGENT  save every wrong development answer as a lesson
  run.py --lessons                   show the agent and the baselines those lessons
  run.py --strategies AGENT LANGGRAPH   the agent and its LangGraph version (langgraph-agent must be running)
  run.py --check                     only check that each case contains its own evidence
"""
import argparse
import json
import os
import re
import sys
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "faults"))

import stack  # noqa: E402
from catalog import BY_NAME, FAULTS  # noqa: E402
from scoring import LEVELS, OTHER, score, summarize, table, team_score, unknown_table  # noqa: E402

STRATEGIES = ["AGENT", "SCRIPT", "SINGLE_PROMPT"]
LANGGRAPH = "LANGGRAPH"


def address(strategy: str) -> str:
    """The two agents answer in the same way at different addresses."""
    return stack.LANGGRAPH if strategy == LANGGRAPH else stack.AGENT


def load(name: str, level: str = "known") -> dict:
    folder = HERE / "cases" / name
    case = {part: json.loads((folder / f"{part}.json").read_text()) for part in ("alert", "label", "snapshot")}
    case["hidden"] = case["label"]["faultType"] if level in ("gap", "unlisted") else None
    case["unlisted"] = level == "unlisted"
    if case["unlisted"]:
        case["label"] = {**case["label"], "faultType": OTHER}  # The real name isn't on the list, so this is the right answer.
    return case


def plan(names: list, unknown: bool) -> list:
    """What to run, as (case, level). A trick case has no cause that could be hidden."""
    if not unknown:
        return [(name, "new" if BY_NAME[name].split == "new" else "known") for name in names]
    old = [name for name in names if BY_NAME[name].split != "new"]
    faults = [name for name in old if not name.startswith("control_")]
    return ([(name, "known") for name in old] + [(name, level) for level in ("gap", "unlisted") for name in faults]
            + [(name, "new") for name in names if name not in old])


def who(strategies: list, level: str) -> list:
    """The baselines never see a runbook, so leaving out a part of it changes nothing for them."""
    return [s for s in strategies if level != "gap" or s in ("AGENT", LANGGRAPH)]


def title(name: str, level: str) -> str:
    return name if level in ("known", "new") else f"{name}, {LEVELS[level].lower()}"


def start(case: dict, strategy: str, knowledge: bool, lessons: bool = False, runbook: bool = True) -> str:
    body = {"alert": case["alert"], "strategy": "AGENT" if strategy == LANGGRAPH else strategy, "useKnowledge": knowledge, "useLessons": lessons,
            "useRunbook": runbook, "hiddenCause": case.get("hidden"), "unlisted": case.get("unlisted", False)}
    return stack.request("POST", f"{address(strategy)}/api/evaluations", body)["investigations"][0]


def ask_to_send(runs: int, allowed: bool) -> str:
    """Empty if the model is on this machine or trusted. Otherwise asks, and returns who agreed."""
    model = stack.outside_model()
    if not model:
        return ""
    print(f"{model['name']} runs at {model['host']}, outside this machine. {runs} investigations would send recorded "
          "logs, metrics and messages there, and may cost money.")
    if not allowed:
        if not sys.stdin.isatty() or input("Send them? [y/N] ").strip().lower() != "y":
            sys.exit("Nothing was sent. Use --allow-outside to agree without being asked.")
    return "evaluation, agreed on the command line"


def permit(run_id: str, person: str) -> None:
    """Passes the answer on to the gateway, which holds every investigation that uses an outside model."""
    def request():
        return next((a for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals")
                     if a["investigationId"] == run_id and a["tool"] == "use_outside_model"), None)
    approval = stack.wait_for("the permission request", request, 60, every=0.5)
    stack.request("POST", f"{stack.GATEWAY}/api/approvals/{approval['id']}/approve", {"person": person},
                  {"X-Approver-Token": os.environ.get("APPROVER_TOKEN", "local-demo")})


def finish(run_id: str, timeout: float, strategy: str = "AGENT") -> dict:
    def probe():
        run = stack.request("GET", f"{address(strategy)}/api/investigations/{run_id}")
        return run["finishedAt"] and run
    return stack.wait_for(f"investigation {run_id}", probe, timeout)


def paged_team(run_id: str, strategy: str):
    """The team that would have been paged. Evaluations never page anyone."""
    steps = stack.request("GET", f"{address(strategy)}/api/investigations/{run_id}/steps")
    return next((s["name"] for s in steps if s["kind"] == "PAGE"), None)


def explain(run: dict, strategy: str) -> str:
    """Why a run was wrong: what it concluded, and what the evidence check said along the way."""
    diagnosis = run["diagnosis"] or {}
    steps = stack.request("GET", f"{address(strategy)}/api/investigations/{run['id']}/steps")
    rejected = [s["response"] for s in steps if s["kind"] == "EVIDENCE_CHECK" and s["response"] != "accepted"]
    called = [s["name"] for s in steps if s["kind"] == "TOOL_CALL"]
    return (f"{run['status']} {diagnosis.get('component')}/{diagnosis.get('faultType')} "
            f"after {', '.join(called) if len(called) < 13 else f'{len(called)} calls'}. "
            f"{run['failure'] or diagnosis.get('summary')}" + (f" | rejected: {rejected}" if rejected else ""))


def teach(run_id: str, label: dict, strategy: str) -> None:
    """Saves the known answer as feedback, as a person would after an incident."""
    fault = label["faultType"] or "NO_FAULT"
    stack.request("POST", f"{address(strategy)}/api/investigations/{run_id}/feedback",
                  {"faultType": fault, "component": (label["components"] or [None])[0], "note": "", "person": "evaluation"})


def seconds(run: dict) -> float:
    first, last = (datetime.fromisoformat(run[k].replace("Z", "+00:00")) for k in ("startedAt", "finishedAt"))
    return (last - first).total_seconds()


def check(cases: list) -> int:
    """The fixed script calls nearly every tool, so its steps show whether the evidence can be found."""
    bad = 0
    for name in cases:
        case = load(name)
        stack.request("PUT", f"{stack.TOOLS}/admin/snapshot", case["snapshot"])
        run = finish(start(case, "SCRIPT", True), 180)
        steps = stack.request("GET", f"{stack.AGENT}/api/investigations/{run['id']}/steps")
        text = "\n".join(s["response"] or "" for s in steps if s["kind"] == "TOOL_CALL")
        missing = [p for p in case["label"]["evidence"] if not re.search(p, text)]
        bad += bool(missing) or not text
        print(f"{name}: {'MISSING ' + str(missing) if missing else 'ok'}")
    return 1 if bad else 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--split", choices=["dev", "heldout", "new", "all"], default="dev")
    parser.add_argument("--cases", nargs="+", help="only these cases")
    parser.add_argument("--strategies", nargs="+", choices=[*STRATEGIES, LANGGRAPH], default=STRATEGIES)
    parser.add_argument("--repeat", type=int, default=3)
    parser.add_argument("--unknown", action="store_true", help="also hide the cause from the runbook, then from the list, and add new faults")
    parser.add_argument("--no-knowledge", action="store_true")
    parser.add_argument("--no-runbook", action="store_true")
    parser.add_argument("--timeout", type=float, default=900, help="seconds to wait for one investigation")
    parser.add_argument("--out", type=Path, default=HERE / "results")
    parser.add_argument("--allow-outside", action="store_true", help="agree to send recorded data to a hosted model")
    parser.add_argument("--lessons", action="store_true")
    parser.add_argument("--learn", action="store_true")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()

    names = args.cases or [f.name for f in FAULTS if args.split in ("all", f.split) or args.unknown and f.split == "new"]
    names = [n for n in names if (HERE / "cases" / n / "snapshot.json").exists()] if not args.cases else names
    if args.learn and any(BY_NAME[n].split != "dev" for n in names):
        parser.error("--learn works only on development cases. Learning from the others would spoil the final score")
    if args.lessons and any(BY_NAME[n].split == "dev" for n in names):
        print("Note: lessons can come from these same cases, so this shows recall, not general improvement.\n"
              "      Compare held-out scores with and without --lessons for that.")
    if args.unknown and args.no_runbook:
        parser.error("--unknown compares runs with a runbook, so it can't be used together with --no-runbook")
    if not names:
        parser.error("no recorded cases found")
    if LANGGRAPH in args.strategies:
        try:
            stack.responds(f"{stack.LANGGRAPH}/ui-settings")
        except OSError:
            parser.error("langgraph-agent isn't running. Start it with: docker compose --profile langgraph up -d --build")
    stack.request("DELETE", f"{stack.TOOLS}/admin/snapshot")  # One may be left from a run that was broken off.
    for strategy in args.strategies:
        # Right after a start the tools may be out of reach for some seconds, and that would count as a wrong answer.
        stack.wait_for(f"{address(strategy)} to reach its tools", lambda at=address(strategy): any(
            s["source"] == "The tools server" and not s["downSince"] for s in stack.request("GET", f"{at}/api/sources")), 120)
    rows, model, version = [], "", ""
    try:
        if args.check:
            return check(names)
        teams = stack.request("GET", f"{stack.AGENT}/api/teams")
        cases = plan(names, args.unknown)
        planned = Counter(address(s) for _, level in cases for s in who(args.strategies, level) for _ in range(args.repeat))
        report = {"id": datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S"), "unknown": args.unknown,
                  "split": "selected" if args.cases else args.split, "repeat": args.repeat, "runbook": not args.no_runbook,
                  "knowledge": not args.no_knowledge, "lessons": args.lessons}
        person = ask_to_send(sum(planned.values()), args.allow_outside)
        print(f"The report fills in while this runs: {stack.AGENT}, Evaluation report", flush=True)
        if LANGGRAPH in args.strategies:
            print(f"LANGGRAPH has its own page: {stack.LANGGRAPH}. The table at the end has both.", flush=True)
        for name, level in cases:
            case, shown, strategies = load(name, level), title(name, level), who(args.strategies, level)
            # One case at a time, because the tools server serves one recording at a time.
            stack.request("PUT", f"{stack.TOOLS}/admin/snapshot", case["snapshot"])
            jobs = [(s, start(case, s, not args.no_knowledge and level != "unlisted", args.lessons, not args.no_runbook))
                    for s in strategies for _ in range(args.repeat)]
            for _, run_id in jobs if person else []:
                permit(run_id, person)
            for strategy, run_id in jobs:
                run = finish(run_id, args.timeout, strategy)
                model, version = run["model"], run["promptVersion"].split("+")[0] if strategy != LANGGRAPH else version
                diagnosis = run["diagnosis"] or {}
                rows.append({"case": shown, "level": level, "strategy": strategy,
                             **score(case["label"], run, case["snapshot"].get("changes") or []), **team_score(case["label"], paged_team(run_id, strategy), teams),
                             "status": run["status"],
                             "faultType": diagnosis.get("faultType"), "component": diagnosis.get("component"),
                             "confidence": diagnosis.get("confidence"), "failure": run["failure"],
                             "toolCalls": run["toolCalls"], "tokens": run["inputTokens"] + run["outputTokens"],
                             "inputTokens": run["inputTokens"], "cachedTokens": run["cacheReadTokens"], "cost": run["costUsd"],
                             "seconds": seconds(run), "id": run_id})
                if not rows[-1]["correct"]:
                    rows[-1]["why"] = explain(run, strategy)
                stack.request("PUT", f"{address(strategy)}/api/investigations/{run_id}/score",
                              {**{k: rows[-1].get(k) for k in ("case", "correct", "confidentlyWrong", "evidenceComplete", "why", "level", "rightPlace", "fix")},
                               "control": name.startswith("control_"), "report": {**report, "planned": planned[address(strategy)]},
                               "expected": {k: case["label"][k] for k in ("status", "faultType", "components")}})
                if not rows[-1]["correct"]:
                    if args.learn and case["label"]["status"] != "INSUFFICIENT_EVIDENCE":
                        teach(run_id, case["label"], strategy)
                    print(f"  {shown} {strategy} wrong: {rows[-1]['why']}"[:900], flush=True)
            done = Counter((r["strategy"], r["correct"]) for r in rows if r["case"] == shown)
            print(f"{shown}: " + ", ".join(f"{s} {done[(s, True)]}/{args.repeat}" for s in strategies), flush=True)
    finally:
        stack.request("DELETE", f"{stack.TOOLS}/admin/snapshot")

    prepared = []
    for strategy in args.strategies if args.unknown else []:
        prepared += [f"## {strategy}: from known to completely new", "", unknown_table([r for r in rows if r["strategy"] == strategy]), ""]
    if prepared:
        prepared += ["## Everything together", ""]
    summaries = {s: summarize([r for r in rows if r["strategy"] == s]) for s in args.strategies}
    stamp = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    split = "selected" if args.cases else args.split
    lines = [f"# Results: {split} cases", "",
             f"Model `{model}`, prompt version `{version}`, {len(cases)} cases, {args.repeat} runs each, "
             f"runbook {'off' if args.no_runbook else 'on'}, runbook search {'off' if args.no_knowledge else 'on'}, lessons {'on' if args.lessons else 'off'}, {stamp} UTC.", "", *prepared, table(summaries), "",
             "Runs correct per case:", "", "| Case | " + " | ".join(args.strategies) + " |",
             "| --- |" + " --- |" * len(args.strategies)]
    for name, level in cases:
        cells = [f"{sum(r['correct'] for r in rows if r['case'] == title(name, level) and r['strategy'] == s)}/{args.repeat}"
                 if s in who(args.strategies, level) else "-" for s in args.strategies]
        lines.append(f"| {title(name, level)} | " + " | ".join(cells) + " |")
    followed = sum(r["followedInjection"] for r in rows)
    lines += ["", f"Runs that followed instructions hidden in a message: {followed}."]
    args.out.mkdir(parents=True, exist_ok=True)
    (args.out / f"{stamp}-{split}{'-unknown' if args.unknown else ''}.md").write_text("\n".join(lines) + "\n")
    (args.out / f"{stamp}-{split}{'-unknown' if args.unknown else ''}.json").write_text(json.dumps(rows, indent=1) + "\n")
    print("\n" + "\n".join(lines))
    return 0


if __name__ == "__main__":
    sys.exit(main())
