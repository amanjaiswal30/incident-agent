#!/usr/bin/env python3
"""Poison message: one unparseable record that order-worker retries forever.

  fault.py inject          publish the bad record
  fault.py check           confirm the symptoms are present
  fault.py alert           wait for Prometheus to fire ConsumerLagHigh
  fault.py reset           skip to the end of the topic and return to healthy
  fault.py repeat --runs 5 do all of it N times and report how often it worked
"""
import argparse
import json
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GROUP, TOPIC, PARTITIONS = "order-worker", "orders", 3
KAFKA_BIN, BROKER = "/opt/kafka/bin", "kafka:9092"
POISON = 'customer-1|{"orderId": "broken", "customerId": "customer-1", "amount": '
HEALTHY_LAG = 15


def compose(*args: str, stdin: str = "", check: bool = True) -> str:
    result = subprocess.run(["docker", "compose", *args], cwd=ROOT, input=stdin, capture_output=True, text=True)
    if check and result.returncode:
        raise RuntimeError(f"docker compose {' '.join(args)} failed:\n{result.stdout}{result.stderr}")
    return result.stdout


def kafka(tool: str, *args: str, stdin: str = "", check: bool = True) -> str:
    return compose("exec", "-T", "kafka", f"{KAFKA_BIN}/{tool}", "--bootstrap-server", BROKER, *args,
                   stdin=stdin, check=check)


def parse_group(text: str) -> dict[int, dict[str, int]]:
    """Reads `kafka-consumer-groups --describe`. Partitions without a committed offset are left out."""
    rows, header = {}, None
    for line in text.splitlines():
        cells = line.split()
        if "PARTITION" in cells and "CURRENT-OFFSET" in cells:
            header = cells
        elif header and len(cells) >= header.index("LAG") + 1:
            row = dict(zip(header, cells))
            if row["TOPIC"] == TOPIC and row["CURRENT-OFFSET"].isdigit():
                rows[int(row["PARTITION"])] = {"offset": int(row["CURRENT-OFFSET"]), "lag": int(row["LAG"])}
    return rows


def group() -> dict[int, dict[str, int]]:
    return parse_group(kafka("kafka-consumer-groups.sh", "--describe", "--group", GROUP, check=False))


def find_stuck(before: dict, after: dict) -> list[int]:
    """Partitions whose committed offset stood still while their lag grew."""
    return [p for p in after if p in before
            and after[p]["offset"] == before[p]["offset"] and after[p]["lag"] > before[p]["lag"]]


def count_failures(log_text: str, partition: int, offset: int) -> int:
    count = 0
    for line in log_text.splitlines():
        try:
            entry = json.loads(line)
        except ValueError:
            continue
        if (isinstance(entry, dict) and entry.get("level") == "ERROR"
                and str(entry.get("partition")) == str(partition) and str(entry.get("offset")) == str(offset)):
            count += 1
    return count


def wait_healthy(timeout: int = 180) -> None:
    deadline = time.monotonic() + timeout
    good, state = 0, {}
    while time.monotonic() < deadline:
        state = group()
        good = good + 1 if len(state) == PARTITIONS and all(r["lag"] <= HEALTHY_LAG for r in state.values()) else 0
        if good == 2:
            return
        time.sleep(3)
    raise RuntimeError(f"not healthy after {timeout}s: {state}")


def inject() -> None:
    kafka("kafka-console-producer.sh", "--topic", TOPIC, "--property", "parse.key=true",
          "--property", "key.separator=|", stdin=POISON + "\n")


def check(window: int = 12) -> dict:
    before = group()
    time.sleep(window)
    after = group()
    stuck = find_stuck(before, after)
    if len(stuck) != 1:
        raise RuntimeError(f"expected one stuck partition, found {stuck}: before={before} after={after}")
    partition = stuck[0]
    offset = after[partition]["offset"]
    others = [r["lag"] for p, r in after.items() if p != partition]
    if len(others) != PARTITIONS - 1 or max(others) > HEALTHY_LAG:
        raise RuntimeError(f"the other partitions should be healthy: {after}")
    logs = compose("logs", "--no-log-prefix", "--since", f"{window}s", "order-worker")
    failures = count_failures(logs, partition, offset)
    if failures < 3:
        raise RuntimeError(f"expected repeated failures at partition {partition} offset {offset}, saw {failures}")
    return {"partition": partition, "offset": offset, "lag": after[partition]["lag"], "failures": failures}


def alert(timeout: int = 150) -> dict:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        with urllib.request.urlopen("http://localhost:9090/api/v1/alerts", timeout=5) as response:
            for item in json.load(response)["data"]["alerts"]:
                if item["labels"]["alertname"] == "ConsumerLagHigh" and item["state"] == "firing":
                    return item["labels"]
        time.sleep(3)
    raise RuntimeError(f"ConsumerLagHigh did not fire within {timeout}s")


def reset() -> None:
    """Kafka only lets an outsider move offsets while the group is inactive, so the worker stops first."""
    compose("stop", "order-worker")
    try:
        for _ in range(20):
            out = kafka("kafka-consumer-groups.sh", "--group", GROUP, "--topic", TOPIC,
                        "--reset-offsets", "--to-latest", "--execute", check=False)
            if "NEW-OFFSET" in out and "Error" not in out:
                break
            time.sleep(3)
        else:
            raise RuntimeError(f"could not reset offsets:\n{out}")
    finally:
        compose("start", "order-worker")
    wait_healthy()


def repeat(runs: int) -> int:
    passed = 0
    for run in range(1, runs + 1):
        try:
            wait_healthy()
            inject()
            time.sleep(4)
            print(f"run {run}: reproduced {check()}", flush=True)
            passed += 1
        except RuntimeError as error:
            print(f"run {run}: FAILED {error}", flush=True)
        reset()
    print(f"reproduced {passed} of {runs}")
    return 0 if passed == runs else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["inject", "check", "alert", "reset", "repeat"])
    parser.add_argument("--runs", type=int, default=5)
    args = parser.parse_args()
    if args.command == "repeat":
        return repeat(args.runs)
    try:
        result = {"inject": inject, "check": check, "alert": alert, "reset": reset}[args.command]()
    except RuntimeError as error:
        print(error, file=sys.stderr)
        return 1
    print(result or f"{args.command}: done")
    return 0


if __name__ == "__main__":
    sys.exit(main())
