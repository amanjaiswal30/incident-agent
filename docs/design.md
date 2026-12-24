# Design

## The loop is written by hand

Spring AI can run tools by itself. This project uses it only to talk to the model, and
[`Investigator`](../agent-service/src/main/java/dev/incidentagent/agent/Investigator.java) runs the loop. That gives
control over four things: limits on calls, tokens and time; a record of every step; what happens when a tool fails;
and refusing an answer that doesn't pass the check. At a limit, the model is told to submit and
nothing else runs. If it still asks for a tool, it gets one more call with only `submit_diagnosis`.

## Quotes are checked, conclusions are not

[`EvidenceCheck`](../agent-service/src/main/java/dev/incidentagent/agent/EvidenceCheck.java) proves that a quote
appears in the result it names, and that an action targets something seen in a result. It can't prove that the
evidence supports the conclusion. Only the evaluation measures that. A rejected answer gets one retry, then the run
ends as "not enough evidence".

## Three checks run before the model is asked

Error logs, the consumer group and recent changes help with nearly every alert. The agent runs them itself and includes them with
the alert, which saves three model calls. They count towards the 12.

- **The cost is freedom:** the model no longer chooses its first steps, so `AGENT` is a little closer to the baselines.
- **Log text now also arrives in the opening message**, not only as a tool result. The prompt still says it is data, and actions
  still need a person.

[Tokens and cost](cost.md) covers this, caching, and why the history isn't summarized.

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

## Nothing leaves the machine without a person

There are only two ways data could go outside, and both ask first:

- **A hosted model.** Everything an investigation reads is sent to it. So the agent asks the gateway for permission before
  it reads or sends anything, once per investigation, and the request needs the approver token. No answer within 10
  minutes means no. A model on this machine needs no permission.
- **A tool that reaches outside.** None exists today. MCP tools can declare `openWorldHint`, and the gateway holds every tool
  that doesn't say it stays inside. A new tool is therefore held until its author has thought about it.

"Inside" means localhost, the Docker network and `host.docker.internal`. Company networks count as outside. Embedding models
must be inside, because every search would otherwise send text out.

**What this doesn't cover:** the rule is in the code, not in a firewall. The language model can't get around it, because it
can only produce text. A developer who adds an HTTP call could. For production, block outgoing traffic at the network too.
Downloading images and the local model is a normal `docker compose` step that a person starts.

## Learning from mistakes

A person tells the agent the real cause. If it was wrong, the pair "concluded X, was Y" is stored with an optional note, and
the next investigation of the same alert sees the most frequent ones.

- **Only people can teach it.** If the model stored its own conclusions, one wrong guess would mislead every later run.
- **Lessons are advice, not evidence.** They have no evidence ID, so a diagnosis can't quote them.
- **The risk is bias.** After three lessons about one cause, a model may see it everywhere. Compare scores with and without
  lessons before relying on them.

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
