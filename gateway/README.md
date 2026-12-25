# gateway

Stands between the agent and every tool. It lets read tools through, holds every change until a person approves it, and refuses anything it
doesn't know. These rules are outside the agent on purpose, so a mistake of the model or a bug in the agent can't get around them.

| Package | What it does |
| --- | --- |
| `policy` | `ToolPolicy` decides about each call. `Redactor` removes secrets from results |
| `approval` | Waiting actions, the decision of a person, and the kill switch |
| `config` | The settings as Java objects |

| | |
| --- | --- |
| Port | 8084: `/mcp` for the agent, `/api` for people |
| Settings | [`config/gateway.yml`](config/gateway.yml) |
| Tables | `approval`, `kill_switch` |

Start reading with [`ToolPolicy`](src/main/java/dev/incidentagent/gateway/policy/ToolPolicy.java).
