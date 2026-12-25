# langgraph-agent

The whole agent a second time, in Python with [LangGraph](https://docs.langchain.com/oss/python/langgraph/overview). It does what [agent-service](../agent-service)
does: the same alerts, runbooks, limits, approvals, further rounds, lessons, paging, budget, metrics and web page. So you can see for
yourself what is different when the framework is different.

Both read the same settings and prompts, and use the same gateway and tools.

## The graph

```mermaid
graph TD;
    begin(["alert"]) --> permission
    permission -.->|refused| stop(["finished"])
    permission -.-> check_sources
    check_sources -.-> opening
    check_sources -.->|nothing answers| notify
    opening -.-> model
    model -.->|asks for tools| run_tools
    run_tools -.-> model
    model -.->|submits| check_diagnosis
    check_diagnosis -.->|rejected| model
    check_diagnosis -.->|accepted, with an action| propose
    check_diagnosis -.->|accepted| notify
    model -.->|a limit is reached| give_up
    give_up --> notify
    propose --> notify
    notify --> finish
    finish -.->|no action| stop
    finish -.-> wait_for_decision
    wait_for_decision -.->|rejected| stop
    wait_for_decision -.->|approved| wait_for_alert
    wait_for_alert -.->|cleared| stop
    wait_for_alert -.->|still firing| try_again
    try_again --> stop
```

`try_again` queues the next round as a new run, or pages the on-call team after the last one. The running service draws the complete graph from its
code at `/graph`. Paste the text into <https://mermaid.live>.

## Run it

It uses the model settings in `.env`, as agent-service does.

**In the place of agent-service.** Same port, same alerts, same page. The page says "LangGraph version" at the top.

```
export COMPOSE_FILE=docker-compose.yml:infra/compose.langgraph.yml
docker compose up -d --build
python3 faults/faults.py inject poison_message      # then watch http://localhost:8083
```

Back to Java: `unset COMPOSE_FILE`, then `docker compose up -d --build`. Each version keeps its records in tables of its own, so you see only its own
investigations.

**Next to agent-service**, to score both on the same recorded cases. Its page is <http://localhost:8085>, and alerts go only to agent-service.

```
docker compose --profile langgraph up -d --build
python3 evals/run.py --cases poison_message --strategies AGENT LANGGRAPH --repeat 1
python3 evals/run.py --unknown --strategies AGENT LANGGRAPH --repeat 1      # also on problems nobody prepared them for
```

Without `--cases` it runs every development case, three times each. With a hosted model that costs about twice as much as for one agent. While both run,
each tells the on-call team about a source that is down, so you see such messages twice.

## Which part is which

| LangGraph | Here | In agent-service |
| --- | --- | --- |
| **State**: what the graph knows, passed from node to node | `State` in [`graph.py`](agent/graph.py) | The fields of `InvestigationRun` |
| **Reducer**: how a node's result is added to the state | `Annotated[list, add_messages]` | `messages.add(...)` |
| **Node**: one step, a function | `model()`, `run_tools()`, `check_diagnosis()` | Methods of `InvestigationRun` |
| **Conditional edge**: decides where to go next | `after_model()`, `after_check()` | The `if`s in `converse()` |
| **Checkpointer**: saves the state after each step | `PostgresSaver`, in [`service.py`](agent/service.py) | None. The conversation is only in memory |
| **`interrupt()`**: stops until somebody answers | `permission()`, `wait_for_decision()`, `wait_for_alert()` | Statuses in the table, and `FollowUps` |

| File | What it does | In agent-service |
| --- | --- | --- |
| [`graph.py`](agent/graph.py) | The investigation. **Start here** | `InvestigationRun`, `EvidenceCollector`, `RunbookProgress`, `JobRunner.act()` |
| [`runner.py`](agent/runner.py) | Takes runs from the queue, continues them after a restart | `QueueWorkers`, `JobRunner`, `JobRecorder` |
| [`followups.py`](agent/followups.py) | Watches approvals and alerts, and wakes up the graph | `FollowUps` |
| [`model.py`](agent/model.py) | OpenAI, Claude, Gemini, Ollama; caching and token counts | `ModelChoice`, `Provider`, `ModelClient`, `LocalModel` |
| [`evidence.py`](agent/evidence.py), [`advice.py`](agent/advice.py) | Checks quotes; earlier incidents as text | `EvidenceCheck`, `Briefing` |
| [`paging.py`](agent/paging.py), [`sources.py`](agent/sources.py) | Who is told, and about which outage | `Paging`, `SourceWatch` |
| [`store.py`](agent/store.py), [`reports.py`](agent/reports.py) | SQL, analytics, evaluation report | The packages `store`, `learning`, `report` |
| [`api.py`](agent/api.py), [`settings.py`](agent/settings.py) | HTTP and settings | The packages `web`, `config` |

Only `graph.py`, a part of `runner.py` and the call in `followups.py` know LangGraph. **Most of an agent in production isn't the framework.**

## What is different

- **A crash costs less here.** The run goes on with the node that was interrupted. agent-service starts the investigation from the beginning and pays for its model
  calls again. The automated checks kill the service while the model thinks, to prove it.
- **A node runs again from its first line** after an interrupt or a crash. Whatever stands before `interrupt()` must be safe to repeat. Here
  the gateway takes care of that: it answers a repeated request with the same approval. A step that was being written down may appear twice on the page.
- **More is stored.** The complete conversation is saved after each step, so the database grows faster. `retention` in `agent.yml` removes both.
- **The control flow is spread out.** In Java the loop is one method to read from top to bottom. Here you follow edges, but the picture is
  free.
- **The safety isn't in the graph.** `interrupt()` is only waiting. For both agents the gateway is what stops an action without an approval.
- **A mistake shows later.** The Java compiler finds a wrong type or name. Python finds it when that line runs, so the tests matter more.

With the scripted model of the automated checks, both take exactly the same steps. **Which one finds more root causes with a real model is not known.** Expect a
small difference: they send the same text to the same model.

## Tests

```
cd langgraph-agent
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/python -m unittest -v tests.test_agent
```

The live checks of agent-service run against this version too: `AGENT_SCHEMA=langgraph` tells them which tables to look at, as in
[`ci.yml`](../.github/workflows/ci.yml).
