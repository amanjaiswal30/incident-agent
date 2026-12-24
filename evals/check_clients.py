#!/usr/bin/env python3
"""Checks that each web client is connected and can't change anything. Needs: docker compose --profile clients up -d"""
import json
import sys
import urllib.error
import urllib.parse
import urllib.request

import run  # noqa: F401  (adds the faults folder to the path)
import stack

KAFKA_UI, POSTGRES_UI, REDIS_UI = "http://localhost:8088", "http://localhost:8086", "http://localhost:8087"


def sql(query: str):
    data = urllib.parse.urlencode({"query": query}).encode()
    with urllib.request.urlopen(urllib.request.Request(POSTGRES_UI + "/api/query", data), timeout=20) as response:
        return json.load(response)


def refused(action) -> bool:
    try:
        action()
    except urllib.error.HTTPError as error:
        return error.code in (400, 403, 405)
    return False


def main() -> int:
    topics = stack.wait_for("Kafka UI", lambda: stack.request("GET", f"{KAFKA_UI}/api/clusters/demo/topics").get("topics"), 180)
    assert "orders" in [t["name"] for t in topics], topics
    groups = stack.request("GET", f"{KAFKA_UI}/api/clusters/demo/consumer-groups/paged")["consumerGroups"]
    assert "order-worker" in [g["groupId"] for g in groups], groups
    assert refused(lambda: stack.request("DELETE", f"{KAFKA_UI}/api/clusters/demo/topics/orders")), "Kafka UI can delete a topic"
    print("ok: Kafka UI shows the topic and the consumer group, and can only read")

    stack.wait_for("the Postgres client", lambda: sql("SELECT count(*) FROM orders")["rows"][0][0] > 0, 60)
    assert refused(lambda: sql("CREATE TABLE written_by_a_client (id INT)")), "the Postgres client can write"
    print("ok: the Postgres client shows the orders, and can only read")

    stack.wait_for("the Redis client", lambda: stack.responds(REDIS_UI), 60)
    page = json.dumps(stack.wait_for("the Redis connection", lambda: stack.request("GET", f"{REDIS_UI}/connections"), 60))
    assert "redis" in page, page
    print("ok: the Redis client is connected")

    assert stack.request("GET", "http://localhost:9093/api/v2/status")["config"], "Alertmanager doesn't answer"
    print("ok: Alertmanager's page answers")
    return 0


if __name__ == "__main__":
    sys.exit(main())
