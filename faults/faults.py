#!/usr/bin/env python3
"""Break the demo system on purpose, and record what the tools would see.

  faults.py list                     show every fault
  faults.py inject poison_message    cause one fault
  faults.py inject random            cause one at random, and don't say which
  faults.py answer                   compare the agent's answer with what was broken
  faults.py drill --runs 5           do that five times in a row, and count
  faults.py reset                    undo it and wait until the system is healthy
  faults.py status                   show what is healthy and what is not
  faults.py logs [--errors]          follow the logs that the agent reads
  faults.py record NAME [NAME ...]   record evaluation cases (all of them without a name)
  faults.py verify --runs 5          prove that the poison message fault is repeatable
"""
import argparse
import json
import random
import sys
import time
from datetime import datetime, timezone

import stack
from catalog import BY_NAME, FAULTS, Fault

sys.path.insert(1, str(stack.ROOT / "evals"))
from scoring import score  # noqa: E402

LAST = stack.ROOT / ".last-fault.json"
CASES = stack.ROOT / "evals" / "cases"
# Harmless changes in every recording, so "there was a recent change" is never enough.
DECOYS = [("order-api", "Updated the log retention policy"), ("payments", "Renewed the TLS certificate")]


def now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def surprises() -> list:
    """Faults for practice. The held-out ones stay out, so nobody tunes the agent on them by accident."""
    return [f for f in FAULTS if f.split == "dev" and f.name != "control_missing_logs"]


def last() -> dict:
    return json.loads(LAST.read_text()) if LAST.exists() else {}


def cause(fault: Fault, secret: bool = False) -> None:
    """Remembers what was broken, so the agent's answer can be compared with it later."""
    problems = stack.health_problems()
    if problems and not secret:
        print("Note: something is wrong already, so the agent may find that instead. python3 faults/faults.py reset repairs it.")
    elif problems:
        raise stack.StackError("Something is wrong already, so the result would mean nothing:\n- " + "\n- ".join(problems)
                               + "\nRun this first: python3 faults/faults.py reset")
    for service, summary in random.sample(DECOYS, k=len(DECOYS)) if secret else []:
        stack.note(service, summary)
    LAST.write_text(json.dumps({"name": fault.name, "at": now(), "secret": secret}))
    fault.inject()


def pick(names: list) -> Fault:
    """Never the same one twice in a row."""
    pool = [BY_NAME[n] for n in names] or surprises()
    return random.choice([f for f in pool if f.name != last().get("name")] or pool)


def investigation(since: str):
    """The first investigation of a live alert since then. Later rounds belong to the same incident."""
    runs = [r for r in stack.request("GET", f"{stack.AGENT}/api/investigations?evaluations=false")
            if r["round"] == 1 and r["startedAt"][:19] >= since[:19]]
    return min(runs, key=lambda r: r["startedAt"], default=None)


def describe(status: str, fault_type, component) -> str:
    return f"{fault_type} in {component}" if status == "DIAGNOSED" else status


def compare(fault: Fault, run: dict) -> bool:
    label, found = fault.label(), run["diagnosis"] or {}
    result = score(label, run)
    stack.request("PUT", f"{stack.AGENT}/api/investigations/{run['id']}/score",
                  {"case": fault.name, "correct": result["correct"], "confidentlyWrong": result["confidentlyWrong"]})
    print(f"  What was broken:  {describe(label['status'], label['faultType'], ' or '.join(label['components']))} ({fault.name})")
    print(f"  What it said:     {describe(run['status'], found.get('faultType'), found.get('component'))}"
          + (f", {found['confidence'].lower()} confidence" if found.get("confidence") else "")
          + (f". {run['failure']}" if run.get("failure") else ""))
    print("  " + ("RIGHT" if result["correct"] else "WRONG, and it was sure" if result["confidentlyWrong"] else "WRONG"), flush=True)
    return result["correct"]


def answer() -> int:
    """Reveals the last fault, but only once the agent has given its own answer."""
    if not last():
        print("Nothing has been broken yet. Run: python3 faults/faults.py inject random")
        return 1
    run = investigation(last()["at"])
    if not run or not run["finishedAt"]:
        print("The agent hasn't finished yet" + (", and may be waiting for you" if run else ": no alert has reached it so far")
              + ". Watch http://localhost:8083, then run this again.")
        return 1
    compare(BY_NAME[last()["name"]], run)
    return 0


def drill(names: list, rounds: int) -> int:
    """Breaks something at random again and again, and counts how often the agent finds it."""
    right = 0
    model = stack.request("GET", f"{stack.AGENT}/api/model")
    if model["outside"]:
        print(f"The agent uses {model['name']} at {model['host']}. Keep http://localhost:8083 open: it asks you in every round before it sends anything.")
    for number in range(1, rounds + 1):
        print(f"\nRound {number} of {rounds}", flush=True)
        stack.reset()
        stack.wait_healthy()
        cause(pick(names), secret=True)
        since = last()["at"]
        print("Something is broken now. Waiting for the agent.", flush=True)

        def finished():
            run = investigation(since)
            if run and run["status"] == "WAITING_FOR_PERMISSION":
                raise stack.StackError("it needs your permission on http://localhost:8083")
            return run and run["finishedAt"] and run

        right += compare(BY_NAME[last()["name"]], stack.wait_for("the agent's answer", finished, 1500))
    print(f"\nRight in {right} of {rounds} rounds. http://localhost:8083 has the details, and the Analytics page adds them up.")
    stack.reset()
    return 0


def record(fault: Fault) -> None:
    stack.reset()
    stack.wait_healthy()
    time.sleep(45)  # Lets the 30-second rates forget the previous fault.
    started = now()
    for service, summary in DECOYS:
        stack.note(service, summary)
    time.sleep(30)  # A healthy stretch at the start of every recording, to compare with.
    fault.inject()
    if fault.alert:
        fired = stack.wait_for(f"alert {fault.alert}", lambda: next(
            (a for a in stack.firing_alerts() if a["labels"]["alertname"] == fault.alert), None), 300)
        alert = {"status": "firing", "labels": fired["labels"], "annotations": fired["annotations"],
                 "startsAt": fired["activeAt"]}
        time.sleep(25)
    else:
        time.sleep(60)
        alert = {"status": "firing", "labels": {"alertname": "ConsumerLagWarning"}, "startsAt": now(),
                 "annotations": {"summary": "Consumer group order-worker has a lag above 1 on topic orders",
                                 "threshold": "1"}}
    snapshot = stack.request("GET", f"{stack.TOOLS}/admin/snapshot?since={started}", timeout=120)
    if fault.name == "control_missing_logs":
        # Without its logs and records, one stuck partition has several possible causes.
        snapshot["logs"] = [line for line in snapshot["logs"] if line["service"] != "order-worker"]
        snapshot["records"] = []
    folder = CASES / fault.name
    folder.mkdir(parents=True, exist_ok=True)
    for name, content in (("alert", alert), ("label", fault.label()), ("snapshot", snapshot)):
        (folder / f"{name}.json").write_text(json.dumps(content, indent=1) + "\n")
    print(f"{fault.name}: recorded {len(snapshot['logs'])} log lines", flush=True)


def record_all(names: list) -> int:
    failed = []
    for fault in [BY_NAME[name] for name in names] if names else FAULTS:
        try:
            record(fault)
        except (stack.StackError, OSError) as error:
            failed.append(fault.name)
            print(f"{fault.name}: FAILED {error}", flush=True)
    stack.reset()
    return 1 if failed else 0


def verify(runs: int) -> int:
    """The fault is present when exactly one partition stops moving and the others keep up."""
    passed = 0
    for run in range(1, runs + 1):
        stack.reset()
        stack.wait_healthy()
        BY_NAME["poison_message"].inject()

        def one_partition_stuck():
            lags = sorted(stack.lag().values())
            return len(lags) == 3 and lags[1] < 20 and lags[2] > 40 and lags

        try:
            print(f"run {run}: reproduced, lag per partition {stack.wait_for('one stuck partition', one_partition_stuck, 60)}",
                  flush=True)
            passed += 1
        except stack.StackError as error:
            print(f"run {run}: FAILED {error}", flush=True)
    stack.reset()
    print(f"reproduced {passed} of {runs}")
    return 0 if passed == runs else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["list", "inject", "answer", "drill", "reset", "status", "logs", "record", "verify"])
    parser.add_argument("names", nargs="*")
    parser.add_argument("--errors", action="store_true", help="with logs: only warnings and errors")
    parser.add_argument("--runs", type=int, default=5, help="with drill and verify: how many rounds")
    args = parser.parse_args()
    if args.command == "answer":
        return answer()
    secret = args.command == "inject" and args.names == ["random"]
    unknown = [name for name in args.names if name not in BY_NAME and not secret]
    if unknown:
        parser.error(f"unknown fault: {', '.join(unknown)}")
    if args.command == "list":
        for fault in FAULTS:
            print(f"{fault.name:32} {fault.split:8} {fault.fault_type or fault.status}")
        return 0
    if args.command == "record":
        return record_all(args.names)
    if args.command == "drill":
        return drill(args.names, args.runs)
    if args.command == "verify":
        return verify(args.runs)
    if args.command == "inject":
        if len(args.names) != 1:
            parser.error("give exactly one fault name, or random")
        cause(pick([]) if secret else BY_NAME[args.names[0]], secret)
        print("Done. " + ("Something is broken, and I won't say what. " if secret else "") + "The alert usually fires within a minute or two. Watch http://localhost:8083"
              "\nWhen the agent has an answer, compare it: python3 faults/faults.py answer")
        return 0
    if args.command == "logs":
        stack.check_started()
        stack.follow_logs(args.errors)
        return 0
    if args.command == "status":
        stack.check_started()
        problems = stack.health_problems()
        print("Healthy" if not problems else "Not healthy:\n- " + "\n- ".join(problems))
        return 1 if problems else 0
    stack.reset()
    stack.wait_healthy()
    print("Healthy. Ready for a fault.")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit() if "logs" in sys.argv[1:2] else sys.exit("\nStopped. Run reset again before the next fault, because this one may be half done.")
    except FileNotFoundError:
        sys.exit("Docker was not found. Install Docker with Compose, then try again.")
    except (stack.StackError, OSError) as error:
        sys.exit(f"Failed: {error}\nLook at: docker compose ps -a")
