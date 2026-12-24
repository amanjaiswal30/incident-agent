# incident-agent

An LLM agent that investigates production incidents, and a way to measure whether it finds the right cause.

A small order system is broken on purpose in 20 different ways. The agent gets the alert, investigates with
read-only tools, and reports a root cause with evidence. It can propose a fix, but a person has to approve it.
Every answer is scored against the known one.

> **Results:** no accuracy figures are published yet. The code, the 24 recorded cases and the scoring are
> complete; a full run with a capable model has not been done. See [Measure it](#measure-it).

## Prerequisites

| Need | Version or amount | Check |
| --- | --- | --- |
| Git | Any recent version | `git --version` |
| Docker with Compose | Compose 2.24.4 or later. Docker Desktop includes it | `docker compose version` |
| Python | 3.9 or later. No packages to install | `python3 --version` |
| Memory for Docker | About 12 GB with the free model, about 6 GB with an API key | `docker info --format "{{.MemTotal}}"` (bytes) |
| Free disk space | About 20 GB with the free model | `docker system df` shows what Docker uses |
| Free ports | 8080, 8082 to 8084, 8090, 8091, 9090, 9100, 9101 | `docker compose up` names a port that is taken |
| Internet | For the first start: images, libraries and the model |  |
| JDK | 17 or later. **Only to change the Java code**; running needs none | `java -version` |

**Not needed:** an API key, Kafka, Postgres, Redis or Ollama on your machine. Docker runs all of them. The memory and disk
figures are estimates.

- **Docker Desktop:** raise the memory under Settings > Resources. The default is often too low.
- **Windows:** use WSL 2 and run the commands inside it.
- **Mac:** Docker can't use the Mac's GPU. The free model is faster in Ollama installed on the Mac itself. Run
  `ollama pull qwen3.5:4b`, then put these lines in `.env`:

```
LLM_BASE_URL=http://host.docker.internal:11434/v1
LLM_MODEL=qwen3.5:4b
LLM_REASONING_EFFORT=none
MAX_DURATION=15m
```

## Try it

**No API key needed:** by default a free model, `qwen3.5:4b`, runs on your own machine.

```
git clone https://github.com/amanjaiswal30/incident-agent
cd incident-agent
docker compose up -d --build                      # the first start also downloads the model, 3.4 GB
python3 faults/faults.py reset                    # waits until everything is healthy
python3 faults/faults.py inject poison_message
```

Open http://localhost:8083. Within about a minute an alert starts an investigation. Watch the steps, then
approve the proposed fix with the approver token `local-demo`. The lag drops back to zero.

**The free model shows how the agent works, not how good it can be.** In one quick check on 4 cases it found the right
cause in 1, and took about 7 minutes per investigation on a 2-core machine.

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

`LLM_MODEL` overrides any default. Set `LLM_PRICES` with it to see what each investigation costs. The model must be able to call tools. The local model is then neither downloaded nor
started, and Docker needs about 6 GB. CI tests all three API formats with a stand-in; no hosted provider has been tried
with a real key yet.

**Only want to see the parts work?** `docker compose -f docker-compose.yml -f infra/compose.fake-model.yml up -d --build` uses a scripted
stand-in that only knows this one fault.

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
4. If it proposes an action, the gateway holds it until a person approves that exact action. Then the agent checks whether
   the alert really cleared. If not, it tries again, knows what was tried, and asks again.
5. If the cause belongs to another team, it asks to page that team, with the evidence.

**Nothing leaves your machine without asking.** The free model runs locally. With a hosted model, each investigation waits
until you allow it, because its logs, metrics and messages are sent to the provider.

**You tune it without changing code.** Limits, budget, metrics, first checks and the description of the system are in
[`config/`](config). A changed file takes a restart, not a build. See [Configuration](docs/configuration.md).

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
| [Design](docs/design.md) | Decisions, trade-offs and known limits |
| [Tokens and cost](docs/cost.md) | Where the tokens go, what reduces them, and what was left out |
| [Runbooks and paging](docs/runbooks.md) | How an investigation proceeds, checking fixes, and who is paged |
| [Configuration](docs/configuration.md) | Every setting, and how to use the agent on another system |
| [Production](docs/production.md) | Secure settings, monitoring and what happens when something stops |
| [Code review](docs/review.md) | What was found, what was fixed and what is still open |
| [Evaluation](docs/evaluation.md) | Metrics, rules for the held-out set, recording cases |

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
python3 evals/run.py                              # 14 development cases, 3 runs each
python3 evals/run.py --no-knowledge               # does runbook search help?
python3 evals/run.py --no-runbook                 # do the runbooks help?
python3 evals/run.py --split heldout              # 10 held-out cases: once, when the prompts are final
```

[docs/evaluation.md](docs/evaluation.md) covers the metrics, the rules for the held-out set and how to record cases.

## Layout

| Folder | What it is |
| --- | --- |
| `config` | Settings: limits, budget, metrics, redaction and the description of the system |
| `demo-system` | The services that break: `order-api`, `order-worker`, a payment stub and a load generator |
| `faults` | How to cause each fault, and its known answer |
| `tools-server` | MCP server with seven read-only tools for the model, and four actions |
| `gateway` | MCP proxy with policy, approvals and a kill switch |
| `agent-service` | The investigation loop, evidence check, API and web page |
| `evals` | Recorded cases, runner, scoring and the end-to-end test |
| `knowledge` | Runbooks for the search tool |

Built with Java 17, Spring Boot 4.2, Spring AI 2.1, the MCP Java SDK, Kafka, Postgres with pgvector, Redis and
Python (standard library only).

## Development

```
./gradlew build
cd evals && python3 -m unittest test_evals
```

CI also starts the whole stack with the scripted model, once with demo settings and once with production settings, and checks the full path: fault, alert, diagnosis, refused
approval, kill switch, approval, fix. It then checks that every recorded case contains its own evidence.

## License

[Apache License 2.0](LICENSE)
