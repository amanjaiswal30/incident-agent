# incident-agent

An LLM agent that investigates production incidents, and a way to measure whether it finds the right cause.

A small order system is broken on purpose in 20 different ways. The agent gets the alert, investigates with
read-only tools, and reports a root cause with evidence. It can propose a fix, but a person has to approve it.
Every answer is scored against the known one.

> **Results:** no accuracy figures are published yet. The code, the 38 recorded cases and the scoring are
> complete; a full run with a capable model has not been done. See [Measure it](#measure-it).

## Prerequisites

| Need | Version or amount | Check |
| --- | --- | --- |
| Git | Any recent version | `git --version` |
| Docker with Compose | Compose 2.24.4 or later. Docker Desktop includes it | `docker compose version` |
| Python | 3.9 or later. No packages to install | `python3 --version` |
| Ollama | For the free model only. From [ollama.com](https://ollama.com/download), on your machine and not in Docker | `ollama --version` |
| Memory for Docker | About 6 GB, plus 1 GB with the web clients. The free model needs about 5 GB more outside Docker | `docker info --format "{{.MemTotal}}"` (bytes) |
| Free disk space | About 20 GB, including 3.4 GB for the free model | `docker system df` shows what Docker uses |
| Free ports | 8080, 8082 to 8084, 8090, 8091, 9090, 9093, 9100, 9101; with the web clients also 8086 to 8088 | `docker compose up` names a port that is taken |
| Internet | For the first start: images, libraries and the model |  |
| JDK | 17 or later. **Only to change the Java code**; running needs none | `java -version` |

**Not needed:** an API key, or Kafka, Postgres and Redis on your machine. Docker runs those three. The memory and disk
figures are estimates.

- **Docker Desktop:** raise the memory under Settings > Resources. The default is often too low.
- **Windows:** use WSL 2 and run the commands inside it.
- **Linux:** Ollama listens only on `localhost`, which containers can't reach. Start it with `OLLAMA_HOST=0.0.0.0 ollama serve`, and
  let your firewall block port 11434 from other machines, because Ollama has no password.

## Try it

**No API key needed:** by default a free model, `qwen3.5:4b`, runs in [Ollama](https://ollama.com/download) on your own machine. Install Ollama and start
it first.

```
git clone https://github.com/amanjaiswal30/incident-agent
cd incident-agent
python3 infra/ollama.py                           # once: downloads the model, 3.4 GB, and prepares it
docker compose --profile clients up -d --build    # with the web clients; without "--profile clients" it needs less memory
python3 faults/faults.py reset                    # waits until everything is healthy
python3 faults/faults.py inject poison_message
```

Open http://localhost:8083 and enter your name and the approver token `local-demo`. Within about a minute an alert starts an
investigation. The page shows each thing the agent looks at, why, and what it found. Then it asks you to approve the fix and shows the proof.

### Does it really work?

One known fault proves little. Let the script break something without telling you what:

```
python3 faults/faults.py reset
python3 faults/faults.py inject random     # one of 12 faults, or harmless traffic that is no fault at all
python3 faults/faults.py answer            # when the agent is done: what was broken, and was it right?
python3 faults/faults.py drill --runs 5    # the same five times in a row, with a count
```

## The page

Everything is on http://localhost:8083:

| Tab | Shows |
| --- | --- |
| **Incidents** | One investigation as a story while it happens: what the agent looked at, why, what it found, and which result became proof. Approvals carry the reason, the proof, what was ruled out and what the fix will do |
| **Analytics** | Cost, time, tokens for each model call, the tools that were used, and how often the cause was right |
| **Evaluation report** | One run of `evals/run.py` in detail: every case, every mistake with its reason, and a comparison with an earlier run |

**The free model shows how the agent works, not how good it can be.** In one quick check on 4 cases it found the right
cause in 1, and took about 7 minutes per investigation on a 2-core machine.

### Choose another model

| You want | Put in `.env` | Then |
| --- | --- | --- |
| The free default | Nothing | `python3 infra/ollama.py` once |
| Another Ollama model | `LOCAL_MODEL=qwen3.5:9b`, for example | `python3 infra/ollama.py`, which checks that it can call tools |
| Ollama on another address | `LOCAL_LLM_URL=http://host.docker.internal:11435/v1`, for example | `OLLAMA_URL=http://localhost:11435 python3 infra/ollama.py` |
| A hosted model | `LLM_API_KEY=` and your key | Nothing. The key takes priority over Ollama |
| Any other server with OpenAI's format | `LLM_BASE_URL` and `LLM_MODEL` | Nothing |

After each change: `docker compose up -d agent-service`.

**Why a script and not only `ollama pull`?** Ollama gives a model room for only 4,096 tokens on most laptops, and silently drops the beginning of
anything longer. An investigation is longer, so the agent would lose its rules and the alert. The script makes a variant with 32,768 tokens, named
`qwen3.5:4b-32k`. It shares its files with the original, so it takes no extra space.

**Want it faster or better?** Use a hosted model from any provider. Run `cp .env.example .env`, paste your key into
`LLM_API_KEY`, and start again. The key selects the provider:

| Provider | Default model | Also set |
| --- | --- | --- |
| OpenAI | `gpt-6-luna` | |
| Claude (Anthropic) | `claude-haiku-5-5` | |
| Gemini | `gemini-3.8-flash` | `LLM_PROVIDER=gemini` if the key isn't recognised |
| Groq | `openai/gpt-oss-120b` | |
| OpenRouter | none | `LLM_MODEL` |
| Mistral, DeepSeek | none | `LLM_PROVIDER` and `LLM_MODEL` |
| Anything else that accepts OpenAI's format | none | `LLM_BASE_URL` and `LLM_MODEL` |

`LLM_MODEL` overrides any default. Set `LLM_PRICES` with it to see what each investigation costs. The model must be able to call tools. Ollama is then not used. CI tests all three API formats with a stand-in; only OpenAI
has been tried with a real key so far.

**Only want to see the parts work?** `docker compose -f docker-compose.yml -f infra/compose.fake-model.yml up -d --build` uses a scripted
stand-in that only knows this one fault.

## Look inside

Start the web clients once:

```
docker compose --profile clients up -d
```

| What | Where | Look at |
| --- | --- | --- |
| The agent | http://localhost:8083 | Incidents, analytics and evaluation reports |
| Kafka | http://localhost:8088 | Topic `orders`, consumer group `order-worker`, and `orders.dlq` after a skip |
| Postgres | http://localhost:8086 | Tables `orders`, `investigation`, `step` and `approval` |
| Redis | http://localhost:8087 | Customer profiles |
| Prometheus | http://localhost:9090 | Metrics. http://localhost:9090/alerts shows the alerts |
| Alertmanager | http://localhost:9093 | Alerts that were sent to the agent |
| Logs | `python3 faults/faults.py logs --errors` | What the agent's `search_logs` reads. Leave out `--errors` to see everything |

The Kafka, Postgres and Redis clients can only read. They need no login, so they listen only on your own machine. To always start them, put
`COMPOSE_PROFILES=clients` in `.env`.

## How it works

```
 demo system                                       agent
 clients -> order-api -> Kafka -> order-worker     Alertmanager -> agent-service <-> LLM
               |                    |                                  |
            payments         Postgres, Redis                        gateway  <- a person approves
                                                                       |
                                                                  tools-server -> live system or a recording
```

1. An alert that names only a symptom starts an investigation.
2. The agent follows the runbook for that alert step by step. If people confirmed a cause for this alert before, the step for
   that cause runs first. The model reads each result and can look closer with other tools.
3. It submits a diagnosis that quotes its evidence. Code checks that each quote exists in a real tool result.
   The page shows each of these steps as it happens, with the reason the model gave for it.
4. If it proposes an action, the gateway holds it until a person approves that exact action. Then the agent checks whether
   the alert really cleared. If not, it tries again, knows what was tried, and asks again.
5. If the cause belongs to another team, it asks to page that team, with the evidence.

**Nothing leaves your machine without asking.** The free model runs locally. With a hosted model, each investigation waits
until you allow it, because its logs, metrics and messages are sent to the provider. With `outside: never` in
[`gateway/config/gateway.yml`](gateway/config/gateway.yml), nothing leaves at all, whatever anyone approves.
A model in your company's own network can be listed there as trusted.

**You tune it without changing code.** Limits, budget, metrics, first checks and the description of the system are in
the `config` folder of the service that uses them. A changed file takes a restart, not a build. See [Configuration](docs/configuration.md).

**It learns from corrected mistakes.** Tell it the real cause on the web page, and later investigations of the same alert
are shown that mistake. The model itself doesn't change; it gets better advice.

**It keeps the bill small.** Prompt caching, shared first checks and short tool results cut the estimated input tokens by about
40%, and every investigation shows what it cost. See [Tokens and cost](docs/cost.md).

It may also answer "no fault" or "not enough evidence", and the evaluation rewards that when it is right.

## Documentation

| Document | For |
| --- | --- |
| [Knowledge transfer](docs/kt.md) | Developers joining the project: walkthrough, labs, how to change things, debugging |
| [Technical page](docs/index.html) | The full technical reference. GitHub shows its source; open it in a browser, or publish it with GitHub Pages |
| [Design](docs/design.md) | Why it is built this way, in plain words, with trade-offs and known limits |
| [Tokens and cost](docs/cost.md) | Where the tokens go, what reduces them, and what was left out |
| [Runbooks and paging](docs/runbooks.md) | How an investigation proceeds, checking fixes, and who is paged |
| [Configuration](docs/configuration.md) | Every setting, and how to use the agent on another system |
| [Production](docs/production.md) | Secure settings, monitoring and what happens when something stops |
| [Code review](docs/review.md) | What was found, what was fixed and what is still open |
| [Evaluation](docs/evaluation.md) | Metrics, problems nobody prepared it for, rules for the held-out set, recording cases |

## Measure it

The agent is compared with two simpler systems that use the same model, output format and evidence check:

| System | How it gathers evidence |
| --- | --- |
| `AGENT` | Follows the runbook, and the model decides when to look closer or stop |
| `SCRIPT` | The same 25 or so tool calls every time, then one conclusion |
| `SINGLE_PROMPT` | Five fixed results, then one conclusion |

If `SCRIPT` wins, an agent isn't worth its cost here. That would be a result too.

```
docker compose up -d --build agent-service gateway tools-server
python3 evals/run.py --strategies AGENT --repeat 1  # a first number: 14 cases, once each
python3 evals/run.py                              # 14 development cases, 3 runs each
python3 evals/run.py --no-knowledge               # does runbook search help?
python3 evals/run.py --no-runbook                 # do the runbooks help?
python3 evals/run.py --unknown                    # known faults, the same with less help, and 12 completely new ones
python3 evals/run.py --split heldout              # 10 held-out cases: once, when the prompts are final
```

To compare the agent with [its LangGraph version](langgraph-agent/README.md), start that with `docker compose --profile langgraph up -d --build` and add
`--strategies AGENT LANGGRAPH`.

The result appears on the page under **Evaluation report** and fills in while it runs. [docs/evaluation.md](docs/evaluation.md) covers the metrics, the rules for the held-out set and how to record cases.

## Layout

| Folder | What it is |
| --- | --- |
| `agent-service/config`, `gateway/config`, `tools-server/config` | The settings of each service |
| `config` | Only `teams.yml`, which all three use |
| `demo-system` | The services that break: `order-api`, `order-worker`, a payment stub and a load generator |
| `faults` | How to cause each fault, its known answer, and practice with random ones |
| [`tools-server`](tools-server/README.md) | MCP server with seven read-only tools for the model, and four actions |
| [`gateway`](gateway/README.md) | MCP proxy with policy, approvals and a kill switch |
| [`agent-service`](agent-service/README.md) | The investigation loop, evidence check, analytics, reports, API and web page |
| [`langgraph-agent`](langgraph-agent/README.md) | The same agent in Python with LangGraph. It can run next to `agent-service` or in its place. Not started by default |
| [`mcp-support`](mcp-support/README.md) | Code that the three services above share |
| `evals` | Recorded cases, runner, scoring and the end-to-end test |
| `knowledge` | Runbooks for the search tool |

Every service is split into packages by responsibility. [Where to find what](docs/kt.md#where-to-find-what) lists them all.

Built with Java 17, Spring Boot 4.2, Spring AI 2.1, the MCP Java SDK, Kafka, Postgres with pgvector, Redis and
Python (standard library only).

## Development

To work on the agent, run it [from your IDE](docs/kt.md#run-the-agent-from-your-ide) with everything else in Docker. That gives you breakpoints and quick
restarts.

```
./gradlew build
cd evals && python3 -m unittest test_evals
```

CI also starts the whole stack with the scripted model, once with demo settings and once with production settings, and checks the full path: fault, alert, diagnosis, refused
approval, kill switch, approval, fix. It then checks that every recorded case contains its own evidence.

## License

[Apache License 2.0](LICENSE)
