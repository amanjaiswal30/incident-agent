# Design

## The loop is written by hand

Spring AI can run tools by itself. This project uses it only to talk to the model, and
[`InvestigationRun`](../agent-service/src/main/java/dev/incidentagent/agent/investigation/InvestigationRun.java) runs the loop. That gives
control over four things: limits on calls, tokens and time; a record of every step; what happens when a tool fails;
and refusing an answer that doesn't pass the check. At a limit, the model is told to submit and
nothing else runs. If it still asks for a tool, it gets one more call with only `submit_diagnosis`.

## Spring AI and an own loop, not LangGraph

LangGraph is the best-known framework for agents, and it is a Python library. There, the loop would be a graph: one node asks the model, one
runs the tools, one checks the evidence, and edges say what comes next. This project uses Java, takes only the access to models from Spring AI, and
writes the loop itself.

**Why**

- The systems around such an agent are often Java services. In the same language it shares their build, security, monitoring and people.
- The loop is one method of about 50 lines. The difficult parts, which are limits, evidence and sources that are down, would be own code in a graph too.
- The project is also for learning. An own loop shows what a framework does.

| | This project | LangGraph in Python |
| --- | --- | --- |
| **Crash during an investigation** | Starts again from the beginning. The model calls are paid twice, but no old result is used | With a checkpointer it continues at the step that was interrupted. That step runs again |
| **Waiting for a person** | The gateway holds the action, in another process. The agent has no other way to the tools | `interrupt()` pauses the graph. The approval is inside the agent, unless you add a gateway as well |
| **Picture of the flow** | Drawn by hand, so it can become outdated | Drawn from the graph |
| **Order of the steps** | Plain Java, easy to follow in a debugger | Spread over nodes and edges. Clearer once there are many branches or several agents |
| **Libraries and examples** | Fewer. New features of the providers often come to Python first | Many |
| **Changing the framework** | Little depends on Spring AI: `ModelClient`, `ModelChoice` and the message classes | State, nodes and edges depend on LangGraph |

**When LangGraph would be the better choice:** a team that works in Python, long runs where a restart is expensive, or several agents that work
together. Java isn't the obstacle to a graph: [LangGraph4j](https://langgraph4j.github.io/langgraph4j) offers graphs, checkpoints and diagrams, and
works with Spring AI.

To compare more than opinions, the repository contains the same agent a second time, written with LangGraph:
[`langgraph-agent`](../langgraph-agent/README.md). That was possible without a change to the gateway or the tools, because they speak MCP. It does
everything agent-service does, can take its place, and has to pass the same live checks. Its README says what turned out to be different.

## Quotes are checked, conclusions are not

[`EvidenceCheck`](../agent-service/src/main/java/dev/incidentagent/agent/investigation/EvidenceCheck.java) proves that a quote
appears in the result it names, and that an action targets something seen in a result. It can't prove that the
evidence supports the conclusion. Only the evaluation measures that. A rejected answer gets one retry, then the run
ends as "not enough evidence".

## Code follows the runbook, the model reads the results

The steps of a [runbook](runbooks.md) are run by code, so they happen in order and can't be forgotten. The model decides what a
result means. One step runs before the model is asked, which saves calls, and each check counts towards the limit.

- **Why not let the model follow a text?** Models skip steps, and then a missing check is hard to notice.
- **Why not a script without a model?** Fixed rules can't weigh results against each other. The `SCRIPT` baseline tests whether that matters.
- **Why isn't a known incident enough?** The same alert has many causes. An earlier one only decides which step comes first.

An alert without a runbook gets three general checks instead.

- **The cost is freedom:** the model doesn't choose its first steps, so `AGENT` is closer to the baselines. `--no-runbook` measures it.
- **Log text now also arrives in the opening message**, not only as a tool result. The prompt still says it is data, and actions
  still need a person.

## The model has to say why

Every tool form gets a required field `why`: what the results show so far, and what this call should settle. The loop removes it before the
tool runs and shows it to the person.

- **Why a form field?** Models often leave out a comment that a prompt asks for, and rarely leave out a required field.
- **Why at all?** An approval is only worth something if a person can judge it. A row of buttons without reasons trains people to click yes.
- **What it doesn't do:** it is the model's own account, not proof of how it decided. Proof is the quote that code has checked, which is why the
  page marks those differently.
- **The cost** is a few dozen output tokens for each call. Whether it changes the accuracy has not been measured.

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
- **The kill switch fails closed.** It is a row in Postgres, because losing it would turn it off. If the
  database can't be read, writes are blocked.
- **Networks back this up.** The agent has no route to the tools server, and its database user can't touch approvals.

## Fixes are checked, not trusted

After an approved action the agent watches the alert. If it keeps firing, a new round starts with what was tried, and the same
action is refused. Watching is a state in the database, so it survives restarts and holds no thread. A rejected action ends
the incident for the agent: a person said no, and proposing alternatives until someone clicks yes would be pressure.

## Nothing leaves the machine without a person

There are three ways data could go outside, and all ask first:

- **A hosted model.** Everything an investigation reads is sent to it. So the agent asks the gateway for permission before
  it reads or sends anything, once per investigation, and the request needs the approver token. No answer within 10
  minutes means no. A model on this machine needs no permission.
- **A page to another team.** Its text contains evidence. The approval shows all of it. A team can be exempted in `teams.yml`, which is a
  decision a person makes in a file.
- **A tool that reaches outside.** None exists today. MCP tools can declare `openWorldHint`, and the gateway holds every tool
  that doesn't say it stays inside. A new tool is therefore held until its author has thought about it.

"Inside" means localhost, the Docker network and `host.docker.internal`. Company networks count as outside,
unless `trusted-destinations` in the gateway's settings names the host. Embedding models
must be inside, because every search would otherwise send text out.

**A click is not a data policy.** The person on call can't judge at night what may leave the company. `outside: never` in `gateway/config/gateway.yml` takes the
choice away: the gateway refuses, and no approval changes that. A company's own model goes into `trusted-destinations`. [Production](production.md#which-model-may-see-company-data) compares the options.

**What this doesn't cover:** the rule is in the code, not in a firewall. The language model can't get around it, because it
can only produce text. A developer who adds an HTTP call could. For production, block outgoing traffic at the network too.
Downloading images is a normal `docker compose` step, and the local model comes with `infra/ollama.py`. A person starts both.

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

## The queue is a database table

An alert becomes a row, and workers claim rows with `FOR UPDATE SKIP LOCKED`. A run belongs to a worker as long as it renews its
lease, so a dead worker's run is found and tried again. Waiting for a person is also just a state, so it holds no thread.

- **Why not Kafka or Redis?** The rows exist anyway, for the history. A second system would have to be kept in step with them.
- **A retry starts from the beginning.** That repeats model calls, but reading is harmless, and half a conversation is hard to resume.
- **An action can't run twice because of it.** The gateway recognises the same request from the same investigation.

## Analytics inside the agent

The numbers come from SQL on the tables that exist anyway. A service of its own would need a copy of the data and a way to keep it current, and
would answer no question better. It becomes worth it when other systems need the data, when it must be kept longer than the retention time, or
when queries slow the investigations down. Prometheus covers live monitoring already.

Live incidents and evaluations are counted apart. An evaluation repeats the same cases on purpose, so mixing them would make every average meaningless.

## One repository, several services

`agent-service`, `gateway` and `tools-server` are separate programs with their own image, database role, network rights and settings.
They are built from one repository as one Gradle multi-project build. **Services are about how things run. Repositories are
about who changes them.**

| Option | Good when | Here |
| --- | --- | --- |
| **One repository, multi-project build** | One team, and changes cross services | **Used.** A new action touches three services and must arrive in one commit |
| Composite build (`includeBuild`) | Parts have their own repositories or releases, and you want to build them together | It adds a second layer of build files and gives nothing while everything is released together |
| Several repositories | Teams release at different times | The shared library would need versions and a registry, and one change would need three pull requests |

**When to split:** when another team owns the gateway, or another product wants to use it. It is the best candidate, because it knows
nothing about investigations. Then publish `mcp-support` as a versioned library, move the gateway out, and use a composite
build on developer machines to work on both at once. Nothing in the code has to change for that.

`demo-system` is the part that could leave first in practice: it is a test target, not a part of the product.

## Recordings

The tools read through one interface with two sources, live and recorded. Filtering and formatting sit above it, so
the agent gets the same tools either way. Recordings make runs comparable, because a live fault never unfolds the same
way twice. They can't show whether a fix works; the end-to-end test covers that for one fault.

## Known limits

- Two services and one topic. Nothing here shows how this behaves with hundreds of services.
- The logs, metrics and faults come from one author. Real incidents are messier and often have several causes.
- The change log names what changed. That makes some faults easier than in real life, even with two harmless changes
  in every case.
- Approvals use one shared token, not user accounts. [The review](review.md) lists this and the other open points.
- Recorded data is loaded for one case at a time, so cases run one after another.
