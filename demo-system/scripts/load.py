"""Sends a steady stream of valid orders to order-api.

POST /config on port 8090 changes the traffic: {"rate": 10, "hot_share": 0.0}
hot_share is the fraction of orders that come from a single customer.
"""
import json
import os
import random
import threading
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, HTTPServer

TARGET = os.environ.get("TARGET", "http://localhost:8080/orders")
DEFAULTS = {"rate": 10, "hot_share": 0.0}
WORKERS = 60
CUSTOMERS = [f"customer-{n}" for n in range(1, 61)]
config = dict(DEFAULTS)


def send() -> None:
    customer = "customer-1" if random.random() < config["hot_share"] else random.choice(CUSTOMERS)
    body = json.dumps({"customerId": customer, "amount": round(random.uniform(5, 200), 2)})
    request = urllib.request.Request(TARGET, body.encode(), {"Content-Type": "application/json"})
    try:
        urllib.request.urlopen(request, timeout=5).close()
    except (OSError, urllib.error.HTTPError):
        pass  # Failures are visible in order-api's own metrics.


class Control(BaseHTTPRequestHandler):
    def do_POST(self) -> None:
        config.update(DEFAULTS, **json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
        self.send_response(204)
        self.end_headers()

    def log_message(self, *args) -> None:
        pass


def main() -> None:
    threading.Thread(target=HTTPServer(("", 8090), Control).serve_forever, daemon=True).start()
    slots = threading.Semaphore(WORKERS)

    def run() -> None:
        try:
            send()
        finally:
            slots.release()

    with ThreadPoolExecutor(WORKERS) as pool:
        due = time.monotonic()
        while True:
            # With every worker busy, wait. Unsent orders are dropped, never queued into a burst.
            slots.acquire()
            pool.submit(run)
            due = max(due + 1 / config["rate"], time.monotonic())
            time.sleep(max(0.0, due - time.monotonic()))


if __name__ == "__main__":
    main()
