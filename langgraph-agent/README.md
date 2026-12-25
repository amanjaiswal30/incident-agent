# langgraph-agent

The same agent a second time, in Python with [LangGraph](https://docs.langchain.com/oss/python/langgraph/overview). It exists to compare two ways of
building an agent, and to learn LangGraph on a problem you already know. **[agent-service](../agent-service) stays the main one.**

Both use the same gateway, tools, prompts, runbooks, limits and evidence rules, so a difference in the score comes from the way the agent is
built, or from chance.

## The graph

```mermaid
graph TD;
    begin(["alert"]) --> permission
    permission -.->|refused| stop(["finished"])
    permission -.-> check_sources
    check_sources -.-> opening
    check_sources -.->|nothing answers| conclude
    opening -.-> model
    model -.->|asks for tools| run_tools
    run_tools -.-> model
    model -.->|submits| check_diagnosis
    check_diagnosis -.->|rejected| model
    check_diagnosis -.->|accepted| conclude
    model -.->|a limit is reached| give_up
    give_up --> conclude
    conclude -.->|evaluation, or no action| stop
    conclude -.-> propose
    propose -.->|rejected| stop
    propose -.->|approved| verify
    verify --> stop
```

The running service draws the complete graph from its code: <http://localhost:8085/graph>. Paste the text into <https://mermaid.live>.

## Try it

With the model settings already in `.env`, as for agent-service. Only providers with OpenAI's format work here.

```
docker compose --profile langgraph up -d --build
python3 evals/run.py --cases poison_message --strategies AGENT LANGGRAPH --repeat 1
```

The table at the end shows both next to each other. Without `--cases` it runs every development case, three times each. With a hosted model
that costs money, about twice as much as for one agent.

To give it a live alert, inject a fault and send the alert yourself. Alertmanager only knows agent-service:

```
python3 faults/faults.py inject poison_message
curl -X POST localhost:8085/api/alerts -H 'Content-Type: application/json' \
  -d '{"alerts": [{"labels": {"alertname": "ConsumerLagHigh"}, "annotations": {"summary": "Orders are waiting"}}]}'
curl localhost:8085/api/investigations
```

Approve on the usual page, <http://localhost:8083>. agent-service investigates the same alert, so you see its request as well.

## Which part is which

| LangGraph | Here | In agent-service |
| --- | --- | --- |
| **State**: what the graph knows, passed from node to node | `State` in [`graph.py`](agent/graph.py) | The fields of `InvestigationRun` |
| **Reducer**: how a node's result is added to the state | `Annotated[list, add_messages]` | `messages.add(...)` |
| **Node**: one step, a function | `model()`, `run_tools()`, `check_diagnosis()` | Methods of `InvestigationRun` |
| **Conditional edge**: decides where to go next | `after_model()`, `after_check()` | The `if`s in `converse()` |
| **Checkpointer**: saves the state after each step | SQLite, in [`service.py`](agent/service.py) | None. Postgres stores the queue and the steps, not the conversation |
| **`interrupt()`**: stops until a person answers | `ask_person()` | The status `WAITING_FOR_PERMISSION`, and `FollowUps` |

[`evidence.py`](agent/evidence.py) and [`gateway.py`](agent/gateway.py) have nothing to do with LangGraph. Checking quotes and controlling
tools is your own work in every framework.

## What the comparison shows so far

- **A crash costs less here.** The run continues with the node that was interrupted, and finished model calls aren't paid again. agent-service starts
  the investigation from the beginning.
- **A node runs again from its first line** after an interrupt or a crash. So nothing in front of it may do harm when it happens twice. Here the
  gateway takes care of that: it answers a repeated request with the same approval.
- **The safety isn't in the graph.** `interrupt()` is only waiting. The gateway is what stops an action without an approval, for both agents.
- **The control flow is spread out.** In Java the loop is one method to read from top to bottom. Here you follow edges, but the picture is free.

Which one finds more root causes is not known yet. That takes an evaluation with a real model, because the stand-in model used in the automated checks follows fixed
rules.

## What it leaves out

Lessons from corrections, further rounds after a fix that didn't help, paging, budgets, metrics, the web page, and the direct APIs of Claude and
Gemini. It keeps its data in SQLite, so only one copy of it can run.

## Tests

```
cd langgraph-agent
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/python -m unittest -v tests.test_agent
```
