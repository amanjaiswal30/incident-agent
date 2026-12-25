"""A stand-in payment provider that can be made slow, unavailable or overloaded.

POST /authorize  answers 200, 503 when down or over its rate limit, or a refusal
POST /config     {"delay_ms": 150, "limit_per_second": 200, "down_for_seconds": 0,
                  "refuse": {"status": 403, "reason": "why"}}
GET  /metrics    Prometheus text
"""
import json
import os
import threading
import time
from collections import Counter, deque
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOG_FILE = os.path.join(os.environ.get("RUNTIME_DIR", ".runtime"), "logs", "payments.jsonl")
DEFAULTS = {"delay_ms": 150, "limit_per_second": 40, "refuse": None}

lock = threading.Lock()
config = dict(DEFAULTS)
down_until = 0.0
recent: deque = deque()
totals: Counter = Counter()


def log(level: str, message: str) -> None:
    line = json.dumps({"@timestamp": datetime.now(timezone.utc).isoformat(), "level": level,
                       "service": "payments", "message": message})
    print(line, flush=True)
    with open(LOG_FILE, "a") as file:
        file.write(line + "\n")


def admit() -> str:
    """Rejected calls count towards the limit too, so hammering a busy provider keeps it busy."""
    now = time.monotonic()
    with lock:
        recent.append(now)
        while recent and recent[0] < now - 1:
            recent.popleft()
        if now < down_until:
            return "down"
        if config["refuse"]:
            return "refused"
        return "overloaded" if len(recent) > config["limit_per_second"] else "ok"


def report() -> None:
    previous: Counter = Counter()
    while True:
        time.sleep(10)
        with lock:
            now = Counter(totals)
        change = now - previous
        previous = now
        if change["down"]:
            log("ERROR", f"Provider unavailable: refused {change['down']} requests in the last 10s")
        if change["refused"] and config["refuse"]:
            log("ERROR", f"Refused {change['refused']} requests in the last 10s: {config['refuse']['reason']}")
        if change["overloaded"]:
            log("WARN", f"Rate limit exceeded: received {sum(change.values()) / 10:.0f} requests/s, "
                        f"limit {config['limit_per_second']}/s, rejected {change['overloaded']} in the last 10s")


class Handler(BaseHTTPRequestHandler):
    def do_POST(self) -> None:
        global down_until
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if self.path == "/config":
            update = json.loads(body)
            with lock:
                down_until = time.monotonic() + update.pop("down_for_seconds", 0)
                config.update(DEFAULTS, **update)
            return self.reply(200, json.dumps(config))
        result = admit()
        if result == "ok":
            time.sleep(config["delay_ms"] / 1000)
        with lock:
            totals[result] += 1
        self.reply({"ok": 200, "refused": (config["refuse"] or {}).get("status", 403)}.get(result, 503), result)

    def do_GET(self) -> None:
        with lock:
            lines = [f'payments_requests_total{{result="{k}"}} {totals[k]}' for k in ("ok", "down", "overloaded", "refused")]
        self.reply(200, "\n".join(lines) + "\n")

    def reply(self, status: int, text: str) -> None:
        try:
            self.send_response(status)
            self.send_header("Content-Length", str(len(text)))
            self.end_headers()
            self.wfile.write(text.encode())
        except BrokenPipeError:
            pass  # The caller gave up waiting.

    def log_message(self, *args) -> None:
        pass


if __name__ == "__main__":
    log("INFO", "payments started")
    threading.Thread(target=report, daemon=True).start()
    ThreadingHTTPServer(("", 8091), Handler).serve_forever()
