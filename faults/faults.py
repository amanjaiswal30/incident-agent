#!/usr/bin/env python3
"""Break the demo system on purpose, and record what the tools would see.

  faults.py list                     show every fault
  faults.py inject poison_message    cause one fault
  faults.py reset                    undo it and wait until the system is healthy
  faults.py status                   show what is healthy and what is not
  faults.py logs [--errors]          follow the logs that the agent reads
  faults.py record NAME [NAME ...]   record evaluation cases (all of them without a name)
  faults.py verify --runs 5          prove that the poison message fault is repeatable
"""
import argparse
import json
import sys
import time
from datetime import datetime, timezone

import stack
from catalog import BY_NAME, FAULTS, Fault

CASES = stack.ROOT / "evals" / "cases"
# Harmless changes in every recording, so "there was a recent change" is never enough.
DECOYS = [("order-api", "Updated the log retention policy"), ("payments", "Renewed the TLS certificate")]


def now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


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
    parser.add_argument("command", choices=["list", "inject", "reset", "status", "logs", "record", "verify"])
    parser.add_argument("names", nargs="*")
    parser.add_argument("--errors", action="store_true", help="with logs: only warnings and errors")
    parser.add_argument("--runs", type=int, default=5)
    args = parser.parse_args()
    unknown = [name for name in args.names if name not in BY_NAME]
    if unknown:
        parser.error(f"unknown fault: {', '.join(unknown)}")
    if args.command == "list":
        for fault in FAULTS:
            print(f"{fault.name:32} {fault.split:8} {fault.fault_type or fault.status}")
        return 0
    if args.command == "record":
        return record_all(args.names)
    if args.command == "verify":
        return verify(args.runs)
    if args.command == "inject":
        if len(args.names) != 1:
            parser.error("give exactly one fault name")
        BY_NAME[args.names[0]].inject()
        print("Done. The alert usually fires within a minute. Watch http://localhost:8083")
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
