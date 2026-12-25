"""Starts everything: settings, database, model, the workers, and the two web servers."""
import logging
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import uvicorn
from langgraph.checkpoint.postgres import PostgresSaver
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from .api import create
from .gateway import Gateway
from .runner import Runner
from .settings import Settings, env, require_strong_secrets, seconds
from .store import Store

log = logging.getLogger("langgraph-agent")


class Management(BaseHTTPRequestHandler):
    """Health and metrics, on a port of their own that only monitoring needs to reach. The addresses are those of Spring Boot."""

    def do_GET(self) -> None:
        if self.path == "/actuator/prometheus":
            status, kind, body = 200, CONTENT_TYPE_LATEST, generate_latest()
        elif self.path.startswith("/actuator/health"):
            status, kind, body = 200, "application/json", b'{"status":"UP"}'
        else:
            status, kind, body = 404, "text/plain", b""
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args) -> None:
        pass


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s", stream=sys.stdout)
    for noisy in ("httpx", "httpx2", "mcp", "google_genai"):
        logging.getLogger(noisy).setLevel(logging.WARNING)
    require_strong_secrets()
    settings = Settings.load()
    store = Store(env("DB_URL", "postgresql://localhost:5432/demo").removeprefix("jdbc:"), env("DB_USER", "langgraph"), env("DB_PASSWORD", "langgraph"))
    store.pool.open(wait=True, timeout=60)
    checkpointer = PostgresSaver(store.pool)
    checkpointer.setup()
    gateway = Gateway(env("GATEWAY_URL", "http://localhost:8084"), env("GATEWAY_TOKEN"), seconds(settings.agent["gateway-timeout"]))
    runner = Runner(settings, store, gateway, settings.model.connect(seconds(settings.model.timeout)), checkpointer)
    app = create(settings, runner)
    runner.begin()
    threading.Thread(target=ThreadingHTTPServer(("", int(env("MANAGEMENT_PORT", "9083"))), Management).serve_forever, daemon=True).start()
    log.info("Using %s at %s, settings %s", settings.model.name, settings.model.host, settings.version)
    # Returns after SIGTERM, when the open requests are answered.
    uvicorn.run(app, host="0.0.0.0", port=int(env("PORT", "8083")), log_level="warning", timeout_graceful_shutdown=5)
    runner.stop()


if __name__ == "__main__":
    main()
