"""Talks to the running Docker Compose stack. Standard library only."""
import json
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOOLS, AGENT, GATEWAY = "http://localhost:8082", "http://localhost:8083", "http://localhost:8084"
LANGGRAPH = "http://localhost:8085"
PROMETHEUS, PAYMENTS, LOAD = "http://localhost:9090", "http://localhost:8091", "http://localhost:8090"
KAFKA = "/opt/kafka/bin"
GROUP, TOPIC = "order-worker", "orders"


class StackError(RuntimeError):
    pass


def say(text: str) -> None:
    print(text, flush=True)


def compose(*args: str, stdin: str = "", check: bool = True) -> str:
    result = subprocess.run(["docker", "compose", *args], cwd=ROOT, input=stdin, capture_output=True, text=True)
    if check and result.returncode:
        raise StackError(f"docker compose {' '.join(args)} failed:\n{result.stdout}{result.stderr}")
    return result.stdout


def request(method: str, url: str, body=None, headers=None, timeout: float = 40):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data, {"Content-Type": "application/json", **(headers or {})}, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as response:
        text = response.read()
    return json.loads(text) if text else None


def wait_for(what: str, probe, timeout: float, every: float = 2):
    """Returns the first truthy result. Connection errors count as "not yet". Reports progress every 10 seconds."""
    started = time.monotonic()
    deadline = started + timeout
    next_report = started + 3
    last = None
    while time.monotonic() < deadline:
        try:
            value = probe()
            if value:
                return value
            last = value
        except (OSError, StackError, ValueError) as error:
            last = error
        if time.monotonic() >= next_report:
            say(f"  waiting for {what}: {time.monotonic() - started:.0f}s of at most {timeout:.0f}s"
                + (f" ({brief(last)})" if last else ""))
            next_report = time.monotonic() + 10
        time.sleep(every)
    raise StackError(f"timed out after {timeout:.0f}s waiting for {what} (last: {last})")


def brief(reason) -> str:
    if isinstance(reason, urllib.error.HTTPError):
        return f"HTTP {reason.code}"
    if isinstance(reason, OSError):
        return "not answering yet"
    return " ".join(str(reason).split())[:260]


def sql(statement: str) -> str:
    # AGENT_SCHEMA=langgraph: the checks look at the tables of the LangGraph version.
    path = f"PGOPTIONS=-c search_path={os.environ.get('AGENT_SCHEMA', 'public')},public"
    return compose("exec", "-T", "-e", path, "postgres", "psql", "-U", "demo", "-d", "demo", "-v", "ON_ERROR_STOP=1",
                   "-qAt", "-c", statement)


def redis(*args: str) -> str:
    return compose("exec", "-T", "redis", "redis-cli", *args).strip()


def produce(key: str, *values: str) -> None:
    compose("exec", "-T", "kafka", f"{KAFKA}/kafka-console-producer.sh", "--bootstrap-server", "kafka:9092",
            "--topic", TOPIC, "--property", "parse.key=true", "--property", "key.separator=|",
            stdin="".join(f"{key}|{value}\n" for value in values))


def kafka_config(settings: str, *entity: str) -> None:
    compose("exec", "-T", "kafka", f"{KAFKA}/kafka-configs.sh", "--bootstrap-server", "kafka:9092", *entity, "--alter",
            "--add-config", settings)


def message_limit(size: int) -> None:
    kafka_config(f"max.message.bytes={size}", "--entity-type", "topics", "--entity-name", TOPIC)


def producer_quota(bytes_per_second: int) -> None:
    """For every client. Kafka doesn't refuse the ones above it, it makes them wait."""
    kafka_config(f"producer_byte_rate={bytes_per_second}", "--entity-type", "clients", "--entity-default")


def consume(topic: str, count: int = 1) -> str:
    return compose("exec", "-T", "kafka", f"{KAFKA}/kafka-console-consumer.sh", "--bootstrap-server", "kafka:9092",
                   "--topic", topic, "--from-beginning", "--max-messages", str(count), "--timeout-ms", "15000",
                   check=False)


def change(service: str, setting: str, value: str, summary: str) -> dict:
    """Changes a setting, records it in the change log and restarts the service."""
    return request("POST", f"{TOOLS}/admin/changes",
                   {"service": service, "setting": setting, "value": value, "summary": summary})


def note(service: str, summary: str) -> dict:
    return request("POST", f"{TOOLS}/admin/changes", {"service": service, "summary": summary})


def query(promql: str) -> dict:
    """Instant query, as {sorted label values: number}."""
    url = f"{PROMETHEUS}/api/v1/query?" + urllib.parse.urlencode({"query": promql})
    return {",".join(v for _, v in sorted(r["metric"].items())): float(r["value"][1])
            for r in request("GET", url)["data"]["result"]}


def lag() -> dict:
    return query(f'sum by (partition) (kafka_consumergroup_lag{{consumergroup="{GROUP}",topic="{TOPIC}"}})')


def firing_alerts() -> list:
    alerts = request("GET", f"{PROMETHEUS}/api/v1/alerts")["data"]["alerts"]
    return [a for a in alerts if a["state"] == "firing"]


def health_problems() -> list:
    """What is still wrong, in words. Empty when the demo system is healthy."""
    problems = []
    lags = lag()
    accepted = sum(query('sum(rate(http_server_requests_seconds_count{job="order-api",uri="/orders",status="202"}[20s]))')
                   .values())
    pending = request("GET", f"{PROMETHEUS}/api/v1/alerts")["data"]["alerts"]
    if len(lags) < 3:
        problems.append("Kafka metrics are not complete yet")
    elif max(lags.values()) >= 20:
        problems.append(f"order-worker is {max(lags.values()):.0f} orders behind")
        error = worker_error()
        if error:
            problems.append(f"it is failing at {error}")
    if accepted <= 8:
        problems.append(f"order-api accepts {accepted:.1f} orders a second, 10 are expected")
    if pending:
        problems.append("alert not cleared: " + ", ".join(sorted({a["labels"]["alertname"] for a in pending})))
    return problems


def wait_healthy(timeout: float = 300) -> None:
    say("Waiting until orders flow normally, usually 1 to 2 minutes")
    good, problems = 0, []

    def probe():
        nonlocal good, problems
        problems = health_problems()
        good = 0 if problems else good + 1
        if good < 3 and problems:
            raise StackError("; ".join(problems))
        return good >= 3

    wait_for("a healthy system", probe, timeout, every=4)


def check_started() -> None:
    """Fails at once, with the command to run, instead of waiting for something that was never started."""
    if not compose("ps", "--services", "--status", "running").split():
        raise StackError("Nothing is running. Start it with: docker compose up -d --build")


def outside_model() -> dict:
    """The model, if using it takes a person's permission. Otherwise an empty dictionary."""
    model = request("GET", f"{AGENT}/api/model")
    policy = request("GET", f"{GATEWAY}/api/policy")
    if not model["outside"] or model["host"] in policy["trustedDestinations"]:
        return {}
    if policy["outside"] == "NEVER":
        raise StackError(f"{model['host']} is outside, and gateway/config/gateway.yml allows nothing to leave this machine")
    return model


def wait_until_up() -> None:
    for name, url in (("tools-server", f"{TOOLS}/actuator/health"), ("prometheus", f"{PROMETHEUS}/api/v1/alerts"),
                      ("payments", f"{PAYMENTS}/metrics"), ("the load generator", f"{LOAD}/config")):
        wait_for(name, lambda: responds(url), 240)


def responds(url: str) -> bool:
    """Any HTTP answer will do, including an error status."""
    try:
        urllib.request.urlopen(url, timeout=5).close()
    except urllib.error.HTTPError:
        pass
    return True


def skip_backlog() -> bool:
    """Moves every partition to its end. Kafka refuses until it has noticed that the worker is gone, up to 45 seconds."""
    output = compose("exec", "-T", "kafka", f"{KAFKA}/kafka-consumer-groups.sh", "--bootstrap-server", "kafka:9092",
                     "--group", GROUP, "--topic", TOPIC, "--reset-offsets", "--to-latest", "--execute", check=False)
    # A refusal prints the table's header too, so only rows prove that something was reset.
    if reset_rows(output) < 3:
        reason = next((line for line in output.splitlines() if "Error" in line), "no answer yet")
        raise StackError(reason)
    return True


def reset_rows(output: str) -> int:
    return sum(1 for line in output.splitlines() if line.split()[:2] == [GROUP, TOPIC])


def worker_error() -> str:
    """The worker's latest error, to explain a backlog that doesn't shrink."""
    for line in reversed(compose("logs", "--no-log-prefix", "--since", "30s", "order-worker", check=False).splitlines()):
        try:
            entry = json.loads(line)
        except ValueError:
            continue
        if isinstance(entry, dict) and entry.get("level") == "ERROR":
            return f"partition {entry.get('partition')} offset {entry.get('offset')}: {entry.get('message', '')[:110]}"
    return ""


def log_line(line: str, errors_only: bool = False) -> str:
    """One JSON log line as text. Empty if it isn't one, or isn't wanted."""
    try:
        entry = json.loads(line)
        level = entry["level"]
        if errors_only and level not in ("ERROR", "WARN"):
            return ""
        place = f" partition={entry['partition']} offset={entry['offset']}" if entry.get("partition") else ""
        return f"{entry['@timestamp'][11:19]} {level:5} {entry.get('service', '?'):12}{place} {entry['message'][:300]}"
    except (ValueError, KeyError, TypeError):
        return ""


def follow_logs(errors_only: bool) -> None:
    say("Times are in UTC. Stop with Ctrl+C.")
    command = ["docker", "compose", "exec", "-T", "payments", "sh", "-c", "tail -n 20 -F /runtime/logs/*.jsonl"]
    with subprocess.Popen(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True) as tail:
        try:
            for line in tail.stdout:
                text = log_line(line, errors_only)
                if text:
                    say(text)
        finally:
            tail.terminate()


def clear_logs() -> None:
    """Error lines of an earlier fault would look like a part of the next one. payments runs as root, so it may."""
    compose("exec", "-T", "payments", "sh", "-c", 'for f in /runtime/logs/*.jsonl; do : > "$f"; done')


def reset() -> None:
    """Undoes every fault, whichever one was active."""
    say("Checking that the services are up")
    check_started()
    wait_until_up()
    say("Undoing any fault")
    compose("start", "redis")
    # After a failed save Redis refuses everything, even a ping, until a save has worked.
    compose("exec", "-T", "-u", "root", "redis", "sh", "-c", "chmod 755 /data; redis-cli bgsave", check=False)
    wait_for("redis", lambda: redis("ping") == "PONG", 30)
    redis("replicaof", "no", "one")
    redis("config", "set", "maxmemory", "0")
    sql("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = 'reporting-job'")
    sql("ALTER ROLE worker PASSWORD 'worker' CONNECTION LIMIT -1")
    sql("ALTER ROLE worker RESET ALL")
    message_limit(1_048_588)  # Kafka's own default.
    producer_quota(1_000_000_000)  # As good as none.
    sql("CREATE INDEX IF NOT EXISTS order_history_customer_id_idx ON order_history (customer_id)")
    sql("SELECT pg_stat_reset()")  # Scan counts from an earlier fault would mislead the next investigation.
    request("POST", f"{PAYMENTS}/config", {})
    request("POST", f"{LOAD}/config", {})
    request("DELETE", f"{TOOLS}/admin/changes")
    say("Restarting order-worker at the end of the topic")
    # Kafka accepts an outside offset change only while the group is inactive, so the worker stops first.
    compose("stop", "order-worker")
    try:
        wait_for("Kafka to accept the reset", skip_backlog, 120)
        clear_logs()
    finally:
        compose("start", "order-worker")
