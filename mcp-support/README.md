# mcp-support

Shared code, not a service. The agent, the gateway and the tools server use it.

| Package | What it does |
| --- | --- |
| `mcp` | Calling tools in another service, and the one way to say that a source did not answer |
| `security` | Tokens between the services, and whether an address is outside this machine |
| `team` | Which team owns what, from [`config/teams.yml`](../config/teams.yml) |
