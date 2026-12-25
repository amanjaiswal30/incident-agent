# Running with production settings

[`infra/compose.prod.yml`](../infra/compose.prod.yml) changes the normal stack: every secret is required, internal calls need
tokens, fault injection and evaluations are off, only the agent and the gateway are published (on this machine only), and the
containers can't write to their disk or gain rights. CI tests it on every push.

**Read [What is still open](review.md#what-is-still-open) first.** This is a secure setup for one machine, not a finished platform.

## Start

```
python3 infra/make_secrets.py        # once; adds random secrets to .env
docker compose -f docker-compose.yml -f infra/compose.prod.yml up -d --build
```

For the first start, also set `POSTGRES_PASSWORD` in `.env`. An existing demo database keeps its old password. Change it with:

```
docker compose exec postgres psql -U demo -d demo -c "ALTER ROLE demo PASSWORD 'your new password'"
```

Open http://localhost:8083. The page asks for two values from `.env`:

- **Access token:** `AGENT_API_TOKEN`
- **Approver token:** `APPROVER_TOKEN`. Give it only to people who may approve actions.

## Who needs which secret

| Secret | Sent by | Checked by |
| --- | --- | --- |
| `AGENT_API_TOKEN` | People, Alertmanager | `agent-service` |
| `APPROVER_TOKEN` | People who approve | `gateway` |
| `GATEWAY_TOKEN` | `agent-service` | `gateway` |
| `TOOLS_TOKEN` | `gateway` | `tools-server` |
| `*_DB_PASSWORD` | Each service | Postgres |

**The agent never has the approver token**, so it can't approve its own actions. To replace a secret, change it in `.env` and run the
`up` command again.

## Which model may see company data?

A hosted model gets everything an investigation reads. The approval asks a person, and `redact` removes common formats, but neither
recognises every secret. **For company data, decide it by policy and not by a click:**

| Choice | Setting |
| --- | --- |
| A model in your own network | `LLM_BASE_URL` with its address. In `gateway/config/gateway.yml`: `outside: never`, and its host name in `trusted-destinations` |
| A provider your company has a contract with | `outside: ask`, and outgoing traffic allowed only to that provider |
| No model outside, whatever anyone clicks | `outside: never`. The gateway refuses the request, and no approval changes that |

```
gateway:
  outside: never
  trusted-destinations: [llm.mycompany.com]
```

The host name must match completely. A trusted model needs no click, and each use is still written down with the file as the one who allowed it. Protect
that file like a firewall rule, with a code review. It is enforced by the gateway, but the call to the model comes from the agent. So block all
other outgoing traffic in the network as well.

## Before a real team uses it

- [ ] Measured the accuracy with the model you will use
- [ ] A proxy with HTTPS and your company's login in front of both ports
- [ ] `UI_ORIGIN` and `PUBLIC_GATEWAY_URL` set to the public addresses
- [ ] Outgoing traffic blocked, except to the model provider
- [ ] `daily-budget-usd` set to what you are willing to lose in a day
- [ ] `redact` extended with your own kinds of secrets
- [ ] `teams.yml` with your teams, and a test page to each channel
- [ ] A dead man's switch for Alertmanager and the agent. The agent reports a source that is down, but nothing here watches those two
- [ ] Database backups. The queue, the approvals and the kill switch are in it
- [ ] Decided which model may see company data, and `outside` set to match
- [ ] Someone gets an alert when the agent itself fails

## Watch the agent

Prometheus collects these from port 9100 of each service:

| Metric | Watch for |
| --- | --- |
| `investigation_waiting` | A number that keeps growing |
| `investigation_finished_total{status}` | A rise of `FAILED` or `INSUFFICIENT_EVIDENCE` |
| `investigation_cost_usd_total` | Spending faster than expected |
| `investigation_duration_seconds` | Slower than the time limit allows |
| `source_up{source}` | 0: the agent can't use that source |
| `investigation_degraded_total` | Investigations that ended without one of their sources |
| `gateway_tool_calls_total{outcome}` | `unreachable` or `refused` |

Examples to adapt:

```
investigation_waiting > 20                                                   # for 10m
increase(investigation_finished_total{status="FAILED"}[1h]) > 3
increase(investigation_cost_usd_total[1h]) > 2
```

Send these to people and not back to the agent.

## What happens when something stops

| Event | Result |
| --- | --- |
| `agent-service` restarts | Running investigations get 20 seconds, then go back to the queue |
| `agent-service` is killed | Another copy, or the same one, takes over after 60 seconds. After two attempts the run ends as failed |
| Any service restarts while a fix is being checked | The check goes on afterwards |
| The gateway dies during an action | The approval becomes `UNKNOWN`. Check by hand; nothing is repeated |
| Prometheus, Kafka or another source is down | The on-call team is told. Investigations run as `DEGRADED` with the other sources. See [Runbooks](runbooks.md#when-something-doesnt-answer) |
| Postgres is down | Nothing starts, no action runs, and the kill switch counts as on |
| The model provider is down | A call is tried three times, then that investigation fails |

A second copy of `agent-service` can share the queue. The gateway and the tools server are meant to run once.
