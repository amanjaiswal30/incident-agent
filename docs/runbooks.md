# Runbooks and paging

## What happens after an alert

```mermaid
flowchart TD
  A[Alert] --> B{Confirmed before?}
  B -->|yes| C[Run the runbook step for that cause first]
  B -->|no| D[Run step 1]
  C --> E[The model reads the results]
  D --> E
  E -->|not clear yet| F[Next step, or a closer look with another tool]
  F --> E
  E -->|cause found| G[Propose one action]
  G --> H{A person approves?}
  H -->|no| Z[Stop. A person takes over]
  H -->|yes| I[Run it, then watch the alert]
  I -->|clear for 30 seconds| R[Resolved]
  I -->|still firing after 3 minutes| N[New round that knows what was tried]
  N --> E
  E -->|every step done, no cause| P[Tell the on-call team]
```

**What asks a person and what doesn't:**

| Step | Asks? |
| --- | --- |
| Reading logs, metrics, records or the database | No. Nothing changes |
| Every action, each time, in every round | **Yes**, with the reason, the proof, what was ruled out and what the action costs |
| Paging a team | **Yes**, unless [`teams.yml`](../config/teams.yml) says `approval: false` for that team |
| Sending data to a hosted model | **Yes**, once per round. Never possible with `outside: never` in `gateway/config/gateway.yml` |

## Runbooks

[`agent-service/config/runbooks.yml`](../agent-service/config/runbooks.yml) has one runbook per alert. A step has a question, the checks that answer it, how to read
the results, the causes it can show and the usual action.

**Code follows the runbook, and the model reads the results.** The agent runs a step's checks itself. The model decides whether to go
on, look closer or conclude. Two rules are enforced:

- It can't answer "no fault" or "not enough evidence" while steps are left, unless a limit is reached.
- It can't propose an action again that ran in an earlier round without success.

It may conclude early if one cause is clear, because running more checks would only cost time.

**An alert without a runbook** still works: the agent runs the checks from `agent.yml`, and the model chooses the rest.

### Add or change one

1. Edit `agent-service/config/runbooks.yml`. Use the exact alert name, and causes from `system.fault-types` in `agent.yml`.
2. Keep the checks of all steps together below `limits.max-tool-calls`, with a few to spare. Each check counts as one, and a check
   that two steps share runs once.
3. `docker compose restart agent-service`. An unknown cause stops the service and is named.

The runbooks in [`knowledge/`](../knowledge) are different: general advice the model can search.

## What it looks at

| Source | Tool | Answers |
| --- | --- | --- |
| Logs | `search_logs` | Which errors, in which service, since when |
| Kafka | `get_consumer_group`, `peek_record` | Is a partition stuck, who owns it, what is in one record |
| Prometheus | `query_metric` | One of 21 metrics over time |
| Postgres | `inspect_database` | Sessions, locks, table scans, indexes |
| Change history | `list_changes` | Recent deploys and settings |
| Runbook articles | `search_knowledge` | General advice, never evidence |

The web page tells each investigation as a story while it runs: the runbook question, what the agent looked at, what it found, and why the model
wants to look further. Results that the diagnosis quotes are marked as proof, with the quoted lines highlighted. **Every step in full** at the end has
the raw requests and answers. `GET /api/investigations/{id}/checks` returns the list of checks, with the sources that were not looked at.

## When something doesn't answer

### The check before the start

**Every investigation starts by asking all six sources whether they answer.** It takes at most a few seconds and no model is involved.

| Result | What happens |
| --- | --- |
| All answer | It runs as usual |
| Some don't | It runs as **DEGRADED**. The list, the investigation and every page say so from the first second. The model is told what is missing and isn't offered those tools. The on-call team is told at once |
| None do | It ends there, without a model call |

`DEGRADED` stays on the investigation afterwards, so nobody mistakes the result for a complete one.

### The check in between

The same check runs every 30 seconds, also when nothing is being investigated. If a source is down for a minute, the on-call team gets one message, and
another when it works again. The top of the web page shows the state now, `GET /api/sources` returns it, and `source_up` is a metric per source.

**This also covers a silent failure: without Prometheus no alert can fire.** The agent notices that by itself.

Both times are in [`agent.yml`](../agent-service/config/agent.yml) under `source-checks`. How long a source may take is `check-timeout` in
[`tools.yml`](../tools-server/config/tools.yml).

**What this can't tell you:**

- **The tools server itself is down.** Messages go through it, so the web page shows the outage at once and the message comes when it works again.
- **Alertmanager is down, or the agent is.** Nothing here watches those. Use a "dead man's switch": an alert that always fires, sent to a service outside
  this system that raises the alarm when it stops arriving.
- **A source answers but has old or missing data.** Only "does it answer" is checked.

### What happens in each case

**"Nothing was found" and "nobody could look" are different answers.** A source that is down never counts as a healthy one.

| What fails | What happens |
| --- | --- |
| A short hiccup | The agent asks once more and carries on |
| One source, such as Prometheus, before or during the investigation | It is skipped for the rest of this investigation, which is marked as degraded. The other sources are used |
| A source that the conclusion needed | The answer is "not enough evidence", and the on-call team is told what couldn't be checked |
| Every tool | No model is called, because it could only guess. The on-call request is recorded, but it can't be delivered while the tools server is down |
| Prometheus, while a fix is being checked | After 6 minutes the state is `NOT_VERIFIED`, and the on-call team is told. No other action is proposed |
| The log folder has no lines at all | The model is told that this doesn't prove there were no errors |

Three rules are enforced in code:

- **"No fault" is refused** while a source is down.
- **An error message can't be quoted as evidence.**
- **The missing sources are written down** with the diagnosis, on the web page and in every page. The model can't change that list.

It can still find a cause without a source, if the others prove it. A bad record is visible in the logs and in Kafka without Prometheus.

## "Have we seen this before?"

When a person answers **Was this right?** on the web page, the cause is stored for that alert. The next time:

- The step that covers the most frequent confirmed cause **runs first**.
- The model is told how often it was that cause, and which action made the alert clear.

**It is a first guess and not an answer.** The same alert can have many causes, so the evidence has to come from this incident.

**The 24 recorded cases are never used for this.** They are the test. An agent that could look them up would get a perfect score and
have learned nothing.

## Did the fix help?

After an approved action the agent watches the alert in Prometheus. The state is on the web page:

| State | Meaning |
| --- | --- |
| `WAITING_FOR_APPROVAL` | Nobody has decided |
| `VERIFYING` | The action ran, and the alert is being watched |
| `RESOLVED` | The alert cleared and stayed clear |
| `NOT_RESOLVED` | It kept firing. A new round starts, at most 3 per incident |
| `NOT_VERIFIED` | Prometheus didn't answer, so nobody knows. Check by hand |
| `CLEARED_ALONE` | The alert cleared before anyone approved |
| `REJECTED`, `EXPIRED`, `FAILED`, `UNKNOWN` | The agent stops, and a person takes over |

**A cleared alert doesn't prove that the diagnosis was right.** A restart can hide a problem for an hour. That is why a cause counts as
known only after a person confirms it.

## Paging another team

Alertmanager tells the team that owns the **alert**. The agent finds who owns the **cause**: orders fail in `order-api`, but `payments` is
slow, so the payments team should know.

[`config/teams.yml`](../config/teams.yml) lists the teams, the components they own and how to reach them.

| The agent concluded | Who is paged |
| --- | --- |
| Cause in a component of another team, high confidence | That team, after approval |
| Cause in a component of the on-call team | Nobody. They have the alert |
| Cause elsewhere, but not sure | The on-call team |
| Not enough evidence, or no fix helped after the last round | The on-call team |
| No fault | Nobody |

- **Code chooses the team, not the model.** Text in a log can't redirect a page.
- **One incident pages a team once**, over all rounds. The database enforces it.
- **The kill switch blocks pages too.**
- **The message contains evidence**, so log lines leave with it if the channel is outside. The approval shows the full text. Personal data in
  common formats has been removed.

### Channels

| Type | What it does |
| --- | --- |
| `inbox` | Shows the page on the web page. The default, and nothing leaves the machine |
| `slack` | Posts to a Slack incoming webhook |
| `webhook` | Sends `team`, `title` and `message` as JSON |

To use Slack: put `SLACK_WEBHOOK_URL=...` in `.env`, add the commented channel in `teams.yml`, name it in a team's `channel`, and run
`docker compose up -d tools-server && docker compose restart gateway agent-service`. **Slack and webhook delivery haven't been tested against
a real service.**

Turn off approval for a team only when you trust the diagnoses, and preferably first for a channel that wakes nobody.

## Measuring it

`python3 evals/run.py` reports **Right team** and **Wrong team paged**. No page is ever sent during an evaluation. To see what the runbooks are
worth, compare with `--no-runbook`.

**Read those scores with care.** The runbooks and the faults have the same author, so a runbook here fits its fault better than in real life.
