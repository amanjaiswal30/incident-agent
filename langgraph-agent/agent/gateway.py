"""The only way to any tool. The gateway decides what may run, exactly as for agent-service."""
import asyncio

import httpx2
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client

TOOLS_SERVER = "The tools server"
UNAVAILABLE = "UNAVAILABLE: "
SOURCES = {"search_logs": "Logs", "get_consumer_group": "Kafka", "peek_record": "Kafka", "query_metric": "Prometheus",
           "list_changes": "Change history", "inspect_database": "Postgres", "search_knowledge": "Runbook articles"}
ALL_SOURCES = ["Logs", "Kafka", "Prometheus", "Change history", "Postgres", "Runbook articles"]
# For the agent's own code. The model isn't offered them.
OWN_TOOLS = ("check_alert", "check_sources")


class Gateway:
    def __init__(self, url: str, token: str = "", timeout: float = 30):
        self.url, self.timeout = url.rstrip("/") + "/mcp", timeout
        self.headers = {"Authorization": f"Bearer {token}"} if token else {}

    def read_tools(self) -> list:
        """Tools that only read, in a fixed order, because a provider can only cache a start that is identical."""
        async def run(session):
            return (await session.list_tools()).tools
        return sorted(({"name": t.name, "description": t.description, "parameters": t.input_schema}
                       for t in self._with_session(run)
                       if t.annotations and t.annotations.read_only_hint and t.name not in OWN_TOOLS), key=lambda t: t["name"])

    def call(self, tool: str, args: dict, investigation: str = "") -> tuple:
        """Returns the text and whether it is an error. No answer from the gateway is a text too, so a run goes on."""
        async def run(session):
            result = await session.call_tool(tool, args, meta={"investigationId": investigation} if investigation else None)
            return "\n".join(c.text for c in result.content if c.type == "text"), bool(result.is_error)
        try:
            return self._with_session(run)
        except Exception as error:  # Connection errors arrive wrapped in groups, so there is no narrower type.
            return f"{UNAVAILABLE}{TOOLS_SERVER} did not answer. Neither did the gateway. {type(error).__name__}", True

    def _with_session(self, run):
        """A new session for each use. Slower than keeping one, but it survives a restart of the gateway."""
        async def connected():
            async with httpx2.AsyncClient(headers=self.headers, timeout=self.timeout) as http:
                async with streamable_http_client(self.url, http_client=http) as streams:
                    async with ClientSession(streams[0], streams[1]) as session:
                        await session.initialize()
                        return await run(session)
        return asyncio.run(connected())


def is_unavailable(text: str) -> bool:
    return text.startswith(UNAVAILABLE)


def nothing_works(text: str) -> bool:
    return text.startswith(UNAVAILABLE + TOOLS_SERVER)


class SourceReport:
    """Which sources answered when they were all asked at once."""

    def __init__(self, text: str):
        """`text` has one line for each source, 'Kafka: ok' or 'Kafka: down, <reason>'."""
        if nothing_works(text):
            self.known, self.down = True, {TOOLS_SERVER: text.split(". ", 1)[-1]}
            return
        states = dict(line.split(": ", 1) for line in text.splitlines() if ": " in line)
        states = {name: state for name, state in states.items() if name in ALL_SOURCES}
        # During a recorded case the live sources aren't asked, so nothing is known about them.
        self.known = bool(states)
        self.down = {name: state.removeprefix("down, ") for name, state in states.items() if state != "ok"}

    @staticmethod
    def ask(gateway) -> "SourceReport":
        """Asks once more if something seems to be down, because many failures last only a moment."""
        first = SourceReport(gateway.call("check_sources", {})[0])
        return SourceReport(gateway.call("check_sources", {})[0]) if first.down else first

    @property
    def nothing_answers(self) -> bool:
        return TOOLS_SERVER in self.down or set(ALL_SOURCES) <= set(self.down)

    def describe(self) -> str:
        if not self.known:
            return "Not checked: the tools work on a recorded case, or they don't support this check."
        return "\n".join(f"{name} does not answer: {reason}" for name, reason in self.down.items()) or "Every source answers."
