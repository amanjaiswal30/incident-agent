# tools-server

The only service that can reach the logs, Kafka, Prometheus and the shop's database. It offers them as MCP tools that return short plain text.

| Package | What it does |
| --- | --- |
| `read` | The tools the model can use: logs, Kafka, metrics, changes, database, articles |
| `action` | The tools that change something, and the pager |
| `change` | The history of deploys and settings, which makes a rollback possible |
| `telemetry` | Where the data comes from: the live system, or a recorded case |
| `knowledge` | The search over the articles in [`knowledge`](../knowledge) |
| `admin` | For the fault scripts and the evaluation; off in production |

| | |
| --- | --- |
| Port | 8082 |
| Settings | [`config/tools.yml`](config/tools.yml) |
| Table | `knowledge_chunk` |

To add a tool, see [Add a read tool](../docs/kt.md#add-a-read-tool). Start reading with
[`LogTools`](src/main/java/dev/incidentagent/tools/read/LogTools.java).
