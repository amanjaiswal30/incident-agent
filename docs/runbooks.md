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
| Every action, each time, in every round | **Yes** |
| Paging a team | **Yes**, unless [`teams.yml`](../config/teams.yml) says `approval: false` for that team |
| Sending data to a hosted model | **Yes**, once per round |

## Runbooks

[`config/runbooks.yml`](../config/runbooks.yml) has one runbook per alert. A step has a question, the checks that answer it, how to read
the results, the causes it can show and the usual action.

**Code follows the runbook, and the model reads the results.** The agent runs a step's checks itself. The model decides whether to go
on, look closer or conclude. Two rules are enforced:

- It can't answer "no fault" or "not enough evidence" while steps are left, unless a limit is reached.
- It can't propose an action again that ran in an earlier round without success.

It may conclude early if one cause is clear, because running more checks would only cost time.

**An alert without a runbook** still works: the agent runs the checks from `agent.yml`, and the model chooses the rest.

### Add or change one

1. Edit `config/runbooks.yml`. Use the exact alert name, and causes from `system.fault-types` in `agent.yml`.
2. Keep the checks of all steps together below `limits.max-tool-calls`, with a few to spare. Each check counts as one, and a check
   that two steps share runs once.
3. `docker compose restart agent-service`. An unknown cause stops the service and is named.

The runbooks in [`knowledge/`](../knowledge) are different: general advice the model can search.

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
