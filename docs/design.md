# Design: why it is built this way

This page doesn't explain how the code works. [The handover guide](kt.md) does that. It answers another question: **why this way, and not
another?**

**One example is used throughout.** A broken order blocks a Kafka partition, and the alert `ConsumerLagHigh` fires. The agent looks at
Kafka and the logs, the model names the cause and quotes its proof, a person approves the fix, and the agent checks that the alert stops.

If you remember one sentence: **the model suggests, code checks, a person approves.**

| Section | The question |
| --- | --- |
| [The loop](#the-loop-is-written-by-hand) | Who controls the conversation with the model? |
| [Java or LangGraph](#spring-ai-and-an-own-loop-not-langgraph) | Why no agent framework, and what does it cost? |
| [Proof](#quotes-are-checked-conclusions-are-not) | Can the model invent things? |
| [Runbook](#code-follows-the-runbook-the-model-reads-the-results) | Who decides what to check first? |
| [Reasons](#the-model-has-to-say-why) | How can a person judge what it does? |
| [List of causes](#fault-types-are-a-closed-list) | Why may the model only pick from a list, and what if the cause isn't on it? |
| [Actions](#actions), [fixes](#fixes-are-checked-not-trusted) | What can go wrong when something is changed? |
| [Privacy](#nothing-leaves-the-machine-without-a-person) | Who sees the logs? |
| [Lessons](#learning-from-mistakes) | Does it learn? |
| [Kafka](#skipping-a-kafka-record), [queue](#the-queue-is-a-database-table), [analytics](#analytics-inside-the-agent), [repository](#one-repository-several-services), [recordings](#recordings) | Decisions about the system around it |
| [Known limits](#known-limits) | What is weak? |

## The loop is written by hand

**The idea.** A model can't open a log file. It only writes text, for example "please run `search_logs`". So code repeats this:

1. Send the model everything that is known so far.
2. It asks for a tool. Code runs the tool.
3. Add the result to the conversation and go back to 1.
4. Stop when the model submits a diagnosis.

That is "the loop". Spring AI can run it for you, and for a simple chatbot that is the better choice.

**What we chose.** Spring AI only talks to the model. The loop is a plain `for` loop in
[`InvestigationRun`](../agent-service/src/main/java/dev/incidentagent/agent/investigation/InvestigationRun.java).

**Why.** Most of the rules sit *between* two calls to the model:

- stop at a limit for calls, tokens or time, and still get an answer
- send a diagnosis back if its proof is invented
- don't accept "I don't know" before every step of the runbook has run
- skip a source for the rest of the run once it is down
- record every step while it happens

Spring AI has places to plug such rules in, but they would be spread over several classes. Here they can be read from top to bottom.

**The price:** more code of our own, and more tests.

## Spring AI and an own loop, not LangGraph

LangGraph is a Python framework in which you draw the loop as boxes (*nodes*) and arrows (*edges*). It runs them, saves the state after each box
and can wait for a person.

**What we chose.** The main version is in Java, because the systems around such an agent are often Java services: the same build, security,
monitoring and people. The project is also for learning, and an own loop shows what a framework does.

To compare more than opinions, the same agent exists a second time in [`langgraph-agent`](../langgraph-agent/README.md). It can take the place of the
Java service and has to pass the same live checks. The rules had to be written there too, because no framework knows them. Saving, continuing and pausing came with LangGraph.

| | The Java version | LangGraph in Python |
| --- | --- | --- |
| **Crash during an investigation** | Starts again from the beginning. The model calls are paid twice, but no old result is used | Continues at the step that was interrupted. That step runs again |
| **Waiting for a person** | The gateway holds the action, in another process | `interrupt()` pauses the graph. Without a gateway the approval would be inside the agent |
| **Picture of the flow** | Drawn by hand, so it can become outdated | Drawn from the graph |
| **Order of the steps** | Plain Java, easy to follow in a debugger | Spread over nodes and edges. Clearer once there are many branches or several agents |
| **Libraries and examples** | Fewer. New features of the providers often come to Python first | Many |
| **Changing the framework** | Little depends on Spring AI | State, nodes and edges depend on LangGraph |

**When LangGraph is the better choice:** a team that works in Python, long runs where a restart is expensive, or several agents that work
together. Java isn't the obstacle to a graph: [LangGraph4j](https://langgraph4j.github.io/langgraph4j) offers graphs and checkpoints too.

## Quotes are checked, conclusions are not

**The problem.** A model can invent something and still sound sure.

**What we chose.** Every tool result gets a number in the order it arrives: `E1`, `E2` and so on, like page numbers. The model has to say where its proof is:

> Cause: a broken message. Proof: `E2` says "Cannot parse order payload".

[`EvidenceCheck`](../agent-service/src/main/java/dev/incidentagent/agent/investigation/EvidenceCheck.java) then searches for exactly that text in `E2`.

| The model says | The check | Result |
| --- | --- | --- |
| `E2` says "Cannot parse order payload" | The text is in `E2` | Accepted |
| `E2` says "disk is full" | It isn't, so it was invented | Sent back once. After that the run ends as "not enough evidence" |
| *Redis is down*, because `E2` says "Cannot parse order payload" | The text is in `E2` | **Accepted, although the conclusion is wrong** |

**The limit** is the last row. A text search can't tell whether a quote supports the conclusion. The [evaluation](evaluation.md) measures how often that goes wrong, and
a person sees the proof before anything is changed. The check also makes sure that an action targets something that was really seen.

## Code follows the runbook, the model reads the results

A [runbook](runbooks.md) is a checklist for one alert: is the consumer running, what changed, is each order slow?

**What we chose.** Code runs the checks of each step in order. The model decides what the results mean. The first step runs before the model is asked,
which saves calls.

- **Why doesn't the model follow the text itself?** Models skip steps, and nobody notices a missing check.
- **Why not a script without a model?** Fixed rules can't weigh results against each other. The `SCRIPT` baseline in the evaluation tests whether that matters.
- **Why isn't a known incident enough?** The same alert has many causes. An earlier one only decides which step comes first.

**The price** is freedom: the model doesn't choose its first steps. A runbook can also lead it the wrong way when the cause isn't in it.
[`run.py --unknown`](evaluation.md#does-it-work-on-problems-nobody-prepared-it-for) measures exactly that. An alert without a runbook gets three general checks.

## The model has to say why

Every tool form has a required field `why`, such as "One partition is stuck, so I want to read that record." The loop removes it before the tool runs and
shows it on the page.

- **Why at all?** A row of buttons without reasons trains people to click yes.
- **Why a form field?** Models often leave out a comment that a prompt asks for, and rarely a required field.
- **The limit:** it is the model's own account, not proof. Proof is the quote that code has checked, so the page marks the two differently.
- **The price:** a few dozen tokens per call. Whether it changes the accuracy hasn't been measured.

## Fault types are a closed list

The model picks one of 20 names, such as `POISON_MESSAGE`, or `OTHER`.

**Why.** Scoring is then a comparison: is it the right name in the right place? No second model has to act as a judge.

**The limit.** The list is a hint that a real engineer doesn't get, so scores on known faults are optimistic. That is why the evaluation also takes the right name off the
list, and has twelve faults that were never on it.

## Actions

The model can only *suggest*, for example "skip the record at offset 98". It never sees a tool that changes something. The gateway, a separate service, holds the suggestion until a person approves.

- **The gateway looks at the tool and its arguments**, never at the model's reasons. A log line can contain text that was written to influence a model. A recorded case tests this.
- **An approval covers one exact action** and expires after 10 minutes. Two quick clicks can't run it twice.
- **Unclear stays unclear.** If the connection breaks during an action, the status is `UNKNOWN` and nothing is tried again, because it may have happened. A person has to look.
- **The kill switch blocks every action.** If its state can't be read, it counts as on.
- **Networks back this up.** The agent has no route to the tools server, and its database user can't touch approvals.

## Fixes are checked, not trusted

"I restarted it" isn't "it works". After an approved action the agent watches the alert. If it keeps firing, a new round starts that knows what was tried and may
not suggest it again.

**If a person rejects an action, the agent stops.** Suggesting one thing after another until someone clicks yes would be pressure.

## Nothing leaves the machine without a person

Data could go outside in three ways, and all of them ask first:

- **To a hosted model.** Everything an investigation reads is sent to it. The agent asks before it reads or sends anything. No answer within 10 minutes means no.
- **In a page to another team.** Its text contains evidence, and the approval shows all of it.
- **Through a tool that reaches outside.** None exists today. The gateway holds every tool that doesn't declare that it stays inside.

"Inside" means localhost, the Docker network and `host.docker.internal`. A company's own model goes into `trusted-destinations`.

**A click is not a data policy.** The person on call can't judge at night what may leave the company. With `outside: never` in `gateway/config/gateway.yml` the gateway refuses, and no approval
changes that. [Production](production.md#which-model-may-see-company-data) compares the options.

**The limit:** the rule is in the code, not in a firewall. The model can't get around it, but a developer who adds an HTTP call could. For production, block outgoing traffic in
the network too.

## Learning from mistakes

This doesn't train the model. A person enters "it said X, but it was Y". That is saved, and the next investigation of the same alert gets it as part of the prompt.

- **Only people can teach it.** If it learned from its own answers, one wrong guess would mislead every later run.
- **Lessons are advice, not proof.** They have no evidence number, so a diagnosis can't quote them.
- **The risk is bias.** After three lessons about one cause, a model may see it everywhere. Compare scores with and without lessons.

## Skipping a Kafka record

Kafka refuses to move the position of a consumer group from outside while the group is running. So `order-worker` does it itself: on the next try it copies the broken
record to `orders.dlq` and returns normally, and that commits the offset. Only a record that is failing at that moment can be skipped.

**The price:** later orders of the same customer are processed without it. The approval says so.

## The queue is a database table

An alert becomes a row. A worker takes one with `FOR UPDATE SKIP LOCKED`, which means "a row that nobody else has". It keeps the row as long as it renews its lease. If the
worker dies, the lease runs out and another one takes over. Waiting for a person is also just a state in that row, so no thread waits.

- **Why not Kafka or Redis?** The rows exist anyway, for the history. A second system would have to be kept in step with them.
- **The price:** workers have to ask the database again and again whether there is work.
- **An action can't run twice because of a retry.** The gateway recognises the same request from the same investigation.

## Analytics inside the agent

The numbers come from SQL on the tables that exist anyway. A separate service would need a copy of the data and answer no question better. It becomes worth it when other systems need the
data, or when the queries slow the investigations down.

Real incidents and evaluations are counted apart. An evaluation repeats the same cases on purpose, so mixing them would make every average meaningless.

## One repository, several services

`agent-service`, `gateway` and `tools-server` are separate programs with their own image, database user, network rights and settings. They are built from one repository as one
Gradle multi-project build. **Services are about how things run. Repositories are about who changes them.**

| Option | Good when | Here |
| --- | --- | --- |
| **One repository, multi-project build** | One team, and changes cross services | **Used.** A new action touches three services and must arrive in one commit |
| Composite build (`includeBuild`) | Parts have their own repositories or releases, and you want to build them together | A second layer of build files that gives nothing while everything is released together |
| Several repositories | Teams release at different times | One change would need three pull requests |

**When to split:** when another team owns the gateway, or another product wants to use it. Publish `mcp-support` as a versioned library, move the gateway out, and use a
composite build on developer machines to work on both. Nothing in the code has to change for that.

## Recordings

A live fault never unfolds the same way twice, so comparing two models on it would be unfair. A recording keeps the logs, metrics, records, changes and database state of one incident.
The tools read through one interface with two sources, live and recorded, so the agent notices no difference.

**The limit:** a recording can't show whether a fix works. The evaluation only judges whether the *right* fix was suggested. The end-to-end test runs one fix for real.

## Known limits

- Two services and one topic. Nothing here shows how this behaves with hundreds of services.
- One author wrote the logs, the metrics and the faults, also the new ones. Real incidents are messier and often have several causes.
- The change log names what changed. That makes some faults easier than in real life, even with two harmless changes in every case.
- Approvals use one shared token, not user accounts. [The review](review.md) lists this and the other open points.
- Recorded data is loaded for one case at a time, so cases run one after another.
