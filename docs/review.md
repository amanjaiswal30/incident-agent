# Code review for production

Reviewed in December 2026: all Java and Python code, SQL, Compose files and workflows. "Fixed" means that the change is in the
code; the last column names the test that covers it.

## Verdict

**The agent can now be run with production settings. That doesn't make it proven in production.** The services are safe to restart, limited in
what they spend and closed to strangers. Two things still stand between this and a real on-call team: nobody has measured how
often a capable model is right, and access uses shared tokens instead of user accounts. See [What is still open](#what-is-still-open).

## High severity

| # | Finding | What could happen | Fix | Covered by |
| --- | --- | --- | --- | --- |
| 1 | The kill switch was stored in a Redis without a volume | A Redis restart turned it **off** without anyone noticing | It is a row in Postgres, checked again by the same statement that claims an action | `check_resilience.py` |
| 2 | Running investigations lived only in memory, and every start marked all open ones as failed | A restart lost them. A second copy of the service would have ended the first one's work | The table is the queue. Runs have a lease, and a run whose worker dies is tried again | `check_resilience.py` |
| 3 | No limit on how many investigations start | An alert storm could start hundreds of paid runs | A queue limit with HTTP 503, a daily budget, and a pause for repeated alerts | `check_resilience.py` (budget) |
| 4 | The APIs had no login, and lessons go into later prompts | Anyone on the network could read logs, start paid runs, or teach the agent something false | Tokens on every internal call, and closed paths by default | `check_production.py`, `SecurityTest` |
| 5 | The published default token and passwords worked everywhere | A forgotten setting would leave approvals open to anyone who read the README | With the `prod` profile a service refuses to start with weak secrets | `check_production.py` |
| 6 | The change endpoint used the service name as a file name | `../../x` wrote a file outside its folder | Only configured service names are accepted | `ChangeLogTest` |

## Medium severity

| # | Finding | Fix | Covered by |
| --- | --- | --- | --- |
| 7 | One failed tool call closed the connection that other investigations were using | The old connection stays open until their calls must have ended | Review only |
| 8 | Undoing an old change also undid a newer one of the same setting | It is refused, with the reason | `ChangeLogTest` |
| 9 | If the gateway died during an action, the approval stayed `APPROVED` forever | It becomes `UNKNOWN` after two minutes, so a person looks | `check_resilience.py` |
| 10 | The gateway and the tools server used the database owner's login | One role per service. The agent can't touch approvals, and the tools can't read investigations | Tried by hand on Postgres 16 |
| 11 | Personal data and secrets in logs went to the model unchanged | The gateway removes common formats first | `ToolPolicyTest` |
| 12 | An investigation waiting for permission held a thread, and lost its place at a restart | Waiting is a state in the database | `check_providers.py` |
| 13 | No metrics and no health checks for the agent itself | Prometheus metrics, readiness checks, JSON logs with the investigation ID | `check_resilience.py` |
| 14 | A permission would have stayed valid after switching to another model | It is checked again before every attempt, for that exact model and address | Review only |
| 15 | Copied logs were kept forever | Deleted after 90 days | SQL tried by hand |
| 16 | Two copies of the tools server loading runbooks at once could fail at start | One transaction with a lock | Review only |

## Low severity

- A decision without a name was accepted. It is now refused.
- An empty alert request caused an internal error. It now gets HTTP 400.
- The web page only worked if the gateway was on `localhost`. The address is a setting.
- A hosted model could take 15 minutes for one reply. The limit is now 60 seconds, with two more tries.
- The result version was a name someone had to remember to change. It now contains a checksum of the settings that influence a result.

## Found by using it

| Finding | Fix |
| --- | --- |
| The free model ran in Docker without a limit. It took the CPU from the demo, which made an alert fire, which started another investigation | It runs in Ollama on the machine itself, where it can use the GPU |
| Ollama gives most laptops room for 4,096 tokens and silently drops the beginning, which is where the rules and the alert are | `infra/ollama.py` makes a variant with 32,768 |
| Approvals were a row of buttons without reasons, so people would simply click yes | Each shows the reason, the proof, what was ruled out and what it costs |
| Trying it always meant the same fault, so a right answer proved nothing | Random faults, and a comparison with what was broken |
| A company's own model counted as outside, because its address has a dot. `never` would have blocked it | `trusted-destinations` names such hosts |
| All settings were in one folder that every container could read | Each service has its own and sees no other |
| Whether data may leave was only ever a person's click | `outside: never` forbids it |

## The largest limit was not a bug

The topic, metrics, components, fault types and the description of the system were written in Java, so the agent could only ever
investigate the demo. They are now in the `config` folder of each service. [Configuration](configuration.md) explains how to point it at another system.

## What is still open

| Open point | Why it matters | What to do |
| --- | --- | --- |
| **Accuracy with a capable model isn't measured** | It is the first question any team will ask | Run `evals/run.py` with a hosted model |
| Shared tokens, no user accounts | The name on an approval is whatever someone typed | Put a proxy with your company's login in front, and take the name from it |
| No encryption between the services | Tokens travel in plain text on the Docker network | Use a service mesh or TLS as soon as they run on more than one machine |
| Logs are read from a shared folder | Real systems use Loki, Elasticsearch or similar | Write another `Telemetry` implementation |
| Outgoing traffic isn't blocked by the network | The permission step is code | Allow only the model provider's address in the firewall |
| One set of recordings at a time, for everyone | A live alert during an evaluation would be answered from the recording | Never evaluate on a production installation. It is turned off there |
| Images are pinned by version, not by digest | A tag can be replaced | Pin digests and scan images in your own registry |
| No load test | The queue is tested for correctness, not for speed | Test with your expected number of alerts |

## One repository or several?

**One.** See [Design](design.md#one-repository-several-services) for the reasons and for when that should change.
