"""Sends a steady stream of valid orders to order-api."""
import json
import os
import random
import time
import urllib.request

TARGET = os.environ.get("TARGET", "http://localhost:8080/orders")
RATE = float(os.environ.get("ORDERS_PER_SECOND", "10"))
CUSTOMERS = [f"customer-{n}" for n in range(1, 61)]


def send() -> None:
    body = json.dumps({"customerId": random.choice(CUSTOMERS), "amount": round(random.uniform(5, 200), 2)})
    request = urllib.request.Request(TARGET, body.encode(), {"Content-Type": "application/json"})
    urllib.request.urlopen(request, timeout=5).close()


def main() -> None:
    sent = failed = 0
    next_report = time.monotonic() + 10
    due = time.monotonic()
    while True:
        try:
            send()
            sent += 1
        except OSError:
            failed += 1
        if time.monotonic() >= next_report:
            print(f"last 10s: sent={sent} failed={failed}", flush=True)
            sent = failed = 0
            next_report += 10
        # Never build up a burst after a slow spell.
        due = max(due + 1 / RATE, time.monotonic())
        time.sleep(max(0.0, due - time.monotonic()))


if __name__ == "__main__":
    main()
