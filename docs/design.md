# Design

## The loop is written by hand

Spring AI can run tools by itself. This project uses it only to talk to the model, and
[`Investigator`](../agent-service/src/main/java/dev/incidentagent/agent/Investigator.java) runs the loop. That gives
control over four things: limits on calls, tokens and time; a record of every step; what happens when a tool fails;
and refusing an answer that doesn't pass the check. At a limit, the model gets one last call and can only submit.

## Quotes are checked, conclusions are not

[`EvidenceCheck`](../agent-service/src/main/java/dev/incidentagent/agent/EvidenceCheck.java) proves that a quote
appears in the result it names, and that an action targets something seen in a result. It can't prove that the
evidence supports the conclusion. Only the evaluation measures that. A rejected answer gets one retry, then the run
ends as "not enough evidence".

## Fault types are a closed list

The model picks one of 20 fault types or `OTHER`. Scoring is then a comparison, with no second model as judge. The
cost is realism: a real on-call engineer doesn't get a list of possible answers, so scores here are optimistic.

## Actions

- **The model never sees a write tool.** It can only name an action in its diagnosis.
- **The gateway decides from the tool and arguments**, never from the model's reasons, because logs and messages can
  contain text written to influence a model. A recorded case tests this.
- **Approval covers one exact action.** It is tied to a hash of tool and arguments, expires after 10 minutes, and is
  claimed by a single conditional `UPDATE`, so two clicks can't run it twice.
- **Unclear outcomes stay unclear.** If the connection drops during an action, the status is `UNKNOWN` and nothing is
  retried. A person has to look.
- **The kill switch fails closed.** If its Redis can't be read, writes are blocked.
- **Networks back this up.** The agent has no route to the tools server, and its database user can't touch approvals.

## Skipping a Kafka record

Kafka rejects an offset change from outside while the consumer group is active. So `order-worker` does it itself: on
the next retry it copies the record to `orders.dlq` and returns normally, which commits the offset. Only a record that
is failing at that moment can be skipped. Later orders from the same customer are then processed without it, and the
approval page says so.

## Recordings

The tools read through one interface with two sources, live and recorded. Filtering and formatting sit above it, so
the agent gets the same tools either way. Recordings make runs comparable, because a live fault never unfolds the same
way twice. They can't show whether a fix works; the end-to-end test covers that for one fault.

## Known limits

- Two services and one topic. Nothing here shows how this behaves with hundreds of services.
- The logs, metrics and faults come from one author. Real incidents are messier and often have several causes.
- The change log names what changed. That makes some faults easier than in real life, even with two harmless changes
  in every case.
- The approval page uses one shared token, not user accounts. It is for a local demo.
- Recorded data is loaded for one case at a time, so cases run one after another.
