# incident-agent

An LLM agent that investigates production incidents, measured on whether it finds the right root cause.

> **Status: Phase 0.** The system that gets broken is built. The agent is not built yet.

The plan is to inject known faults into a small Kafka, Redis and Postgres system, let an agent
investigate with read-only tools, and score its diagnosis against the known answer. It will be compared
with a single LLM prompt and with a fixed script, to show whether an agent is needed at all.

## Run it

You need Docker and Python 3.9 or later.

```
docker compose up -d --build
python3 faults/poison_message/fault.py inject
python3 faults/poison_message/fault.py check
python3 faults/poison_message/fault.py reset
```

Prometheus is at http://localhost:9090. Watch `kafka_consumergroup_lag`: after `inject`, one partition
climbs and the other two stay near zero. The `ConsumerLagHigh` alert fires after about a minute.

## How the demo system works

```
load-generator -> order-api -> Kafka "orders" (3 partitions) -> order-worker -> Postgres, Redis
```

`order-worker` is fragile on purpose. It retries every failure forever and has no dead-letter topic, so
a single record it can't parse blocks that partition for good.

## Faults

| Fault | What happens | Known answer |
| --- | --- | --- |
| [`poison_message`](faults/poison_message) | One unparseable record is retried forever | [`label.json`](faults/poison_message/label.json) |

## Roadmap

- [x] **0. Demo system** and the first reproducible fault
- [ ] **1. First diagnosis:** three read-only MCP tools and the agent loop
- [ ] **2. Measurement:** recorded snapshots, scoring, two baselines
- [ ] **3. More faults** and runbook search
- [ ] **4. Gateway:** human approval for every state-changing action
- [ ] **5. Results** on held-out faults

## Development

```
./gradlew build                                        # Java 17 or later
cd faults/poison_message && python3 -m unittest -v
```

CI starts the full stack and requires the fault to reproduce 5 times out of 5.

## License

[Apache License 2.0](LICENSE)
