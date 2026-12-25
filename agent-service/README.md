# agent-service

The agent. It receives an alert, finds the cause with the help of a language model, and proposes a fix. It can't change anything itself: its
only way to any tool is the [gateway](../gateway).

**How one alert travels through the packages**

```
web            AlertController receives the alert
  queue        InvestigationService saves it, QueueWorkers takes it, JobRunner runs it
    investigation   InvestigationRun is the loop: ask the model, run tools, check the diagnosis
      llm           ModelClient sends the conversation to the model
      source        which tool reads which system, and whether that system answers
  followup     after the diagnosis: wait for approval, check the fix, page a team
store          the database tables behind all of this
```

`learning` holds corrections from people, `report` the numbers over many runs, and `config` the settings.

| | |
| --- | --- |
| Port | 8083, for the web page and the API |
| Settings | [`config/agent.yml`](config/agent.yml), [`config/runbooks.yml`](config/runbooks.yml); secrets come from `.env` |
| Tables | `investigation`, `step`, `lesson`, `source_status` |
| Web page | [`src/main/resources/static`](src/main/resources/static) |
| Run it from an IDE | [Knowledge transfer](../docs/kt.md#run-the-agent-from-your-ide) |

Start reading with [`InvestigationRun`](src/main/java/dev/incidentagent/agent/investigation/InvestigationRun.java).
