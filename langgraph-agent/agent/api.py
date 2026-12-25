"""The HTTP interface. It is the same as that of agent-service, so the web page, Alertmanager and the scripts work with both."""
import asyncio
import hmac
import uuid
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Literal
from zoneinfo import ZoneInfo

from fastapi import FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse, PlainTextResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from . import reports
from .runner import QueueFull, Runner
from .settings import Settings, env
from .store import MAX_NOTE, NO_FAULT


class Webhook(BaseModel):
    """The body that Alertmanager sends. Its other fields aren't needed."""
    alerts: list[dict]


class Evaluation(BaseModel):
    alert: dict
    strategy: Literal["AGENT", "SCRIPT", "SINGLE_PROMPT"]
    useKnowledge: bool = False
    useLessons: bool = False
    useRunbook: bool | None = None
    hiddenCause: str | None = None
    unlisted: bool | None = None


class Feedback(BaseModel):
    faultType: str | None = None
    component: str | None = None
    note: str | None = None
    person: str | None = None


def alert_of(body: dict) -> dict:
    alert = {name: body.get(name) for name in ("status", "labels", "annotations", "startsAt", "fingerprint")}
    alert["labels"], alert["annotations"] = alert["labels"] or {}, alert["annotations"] or {}
    for part in ("labels", "annotations"):
        if not isinstance(alert[part], dict) or not all(isinstance(value, str) for value in alert[part].values()):
            raise HTTPException(400, f"{part} must be texts")
    return alert


def create(settings: Settings, runner: Runner) -> FastAPI:
    @asynccontextmanager
    async def lifespan(_app):
        yield
        await asyncio.to_thread(runner.stop)  # Here and not after the server has ended, because uvicorn ends the whole process.

    app = FastAPI(title="Incident agent, LangGraph version", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)
    store, agent = runner.store, settings.agent
    token, static = env("AGENT_API_TOKEN"), Path(env("STATIC_DIR", str(Path(__file__).resolve().parents[2] / "agent-service/src/main/resources/static")))

    @app.middleware("http")
    async def access(request: Request, proceed):
        """The page itself is open. Everything it shows needs the token, and so does starting an investigation."""
        given = request.headers.get("authorization", "").encode()
        if token and request.url.path.startswith("/api") and not hmac.compare_digest(given, f"Bearer {token}".encode()):
            return JSONResponse({"message": "Unauthorized"}, 401)
        return await proceed(request)

    @app.exception_handler(HTTPException)
    async def failed(_request, error: HTTPException):
        return JSONResponse({"message": error.detail}, error.status_code)

    @app.exception_handler(RequestValidationError)
    async def incomplete(_request, error: RequestValidationError):
        return JSONResponse({"message": "; ".join(f"{'.'.join(map(str, e['loc'][1:]))}: {e['msg']}" for e in error.errors())}, 400)

    @app.exception_handler(QueueFull)
    async def queue_full(_request, error: QueueFull):
        """Alertmanager sends the alert again after a 503, so nothing is lost."""
        return JSONResponse({"message": str(error)}, 503, {"Retry-After": "60"})

    def found(run_id: uuid.UUID) -> dict:
        run = store.find(str(run_id))
        if not run:
            raise HTTPException(404, "Not found")
        return run

    def evaluations_only() -> None:
        if not agent["evaluations-enabled"]:
            raise HTTPException(404, "Evaluations are turned off")

    # --- the way in --------------------------------------------------------------------------------------------------

    @app.post("/api/alerts", status_code=202)
    def alerts(webhook: Webhook):
        """An alert that is already being investigated is ignored."""
        options = {"useKnowledge": True, "useLessons": True, "proposeActions": True, "useRunbook": True}
        started = []
        for alert in map(alert_of, webhook.alerts):
            if alert["status"] != "resolved":
                key = alert["fingerprint"] or "{" + ", ".join(f"{k}={v}" for k, v in sorted(alert["labels"].items())) + "}"
                started.append(runner.start(alert, key, "AGENT", options))
        return {"investigations": [run_id for run_id in started if run_id]}

    @app.post("/api/evaluations", status_code=202)
    async def evaluate(request: Request):
        """For evaluation: choose the strategy, allow repeats, and never propose an action."""
        evaluations_only()
        try:
            body = Evaluation.model_validate(await request.json())
        except ValueError:
            raise HTTPException(400, "alert and strategy are required") from None
        if body.hiddenCause and body.hiddenCause not in settings.fault_names:
            raise HTTPException(400, "hiddenCause is not a fault type")
        options = {"useKnowledge": body.useKnowledge, "useLessons": body.useLessons, "proposeActions": False, "useRunbook": body.useRunbook is not False,
                   "hiddenCause": body.hiddenCause, "unlisted": body.unlisted is True}
        return {"investigations": [runner.start(alert_of(body.alert), f"evaluation-{uuid.uuid4()}", body.strategy, options)]}

    # --- investigations ----------------------------------------------------------------------------------------------

    @app.get("/api/investigations")
    def latest(evaluations: bool | None = None):
        return store.latest(evaluations)

    @app.get("/api/investigations/{run_id}")
    def find(run_id: uuid.UUID):
        return found(run_id)

    @app.get("/api/investigations/{run_id}/steps")
    def steps(run_id: uuid.UUID):
        return store.steps(str(run_id))

    @app.get("/api/investigations/{run_id}/checks")
    def checks(run_id: uuid.UUID):
        return reports.coverage(store.steps(str(run_id)))

    @app.post("/api/investigations/{run_id}/feedback")
    def feedback(run_id: uuid.UUID, body: Feedback):
        """A person says what the real cause was. If the agent was wrong, later investigations are told."""
        run = found(run_id)
        if not run["diagnosis"]:
            raise HTTPException(409, "This investigation has no conclusion to correct")
        if body.faultType not in [NO_FAULT, *settings.fault_names]:
            raise HTTPException(400, "faultType must be one of the listed values")
        if body.faultType != NO_FAULT and body.component not in agent["system"]["components"]:
            raise HTTPException(400, f"component must be one of {agent['system']['components']}")
        if not (body.person or "").strip():
            raise HTTPException(400, "person is required")
        if len(body.note or "") > MAX_NOTE:
            raise HTTPException(400, f"note can have at most {MAX_NOTE} characters")
        return store.save_lesson(run, body.model_dump())

    @app.put("/api/investigations/{run_id}/score", status_code=204)
    def score(run_id: uuid.UUID, body: dict):
        evaluations_only()
        if not store.score(str(run_id), body):
            raise HTTPException(404, "Not found")

    # --- about the service -------------------------------------------------------------------------------------------

    @app.get("/api/answers")
    def answers():
        return {"faultTypes": [NO_FAULT, *settings.fault_names], "components": agent["system"]["components"]}

    @app.get("/api/model")
    def model():
        return {"name": settings.model.name, "host": settings.model.host, "outside": settings.model.outside}

    @app.get("/api/teams")
    def teams():
        return {"onCall": settings.teams["on-call"], "owners": {part: team["name"] for team in settings.teams["teams"] for part in team["owns"]}}

    @app.get("/api/sources")
    def sources():
        return store.sources()

    @app.get("/api/analytics")
    def analytics(days: int = 7, evaluations: bool = False, zone: str = "UTC"):
        if not 1 <= days <= reports.MAX_DAYS:
            raise HTTPException(400, f"days must be 1 to {reports.MAX_DAYS}")
        try:
            ZoneInfo(zone)
        except (OSError, ValueError, KeyError):
            raise HTTPException(400, "Unknown time zone") from None
        return reports.analytics(store, agent["daily-budget-usd"], days, evaluations, zone)

    @app.get("/api/evaluations")
    def evaluation_reports():
        return reports.evaluation_reports(store)

    @app.get("/api/evaluations/{report}")
    def evaluation_report(report: str):
        return reports.evaluation_runs(store, report)

    # --- the page ----------------------------------------------------------------------------------------------------

    @app.get("/graph")
    def graph():
        """The graph as Mermaid text, drawn from the code."""
        return PlainTextResponse(runner.graph.get_graph().draw_mermaid())

    @app.get("/ui-settings")
    def ui_settings():
        """What the page must know before a person has entered a token. Nothing here is secret."""
        return {"gatewayUrl": env("PUBLIC_GATEWAY_URL", "http://localhost:8084"), "needsToken": bool(token), "name": "LangGraph version"}

    @app.get("/")
    def page():
        return FileResponse(static / "index.html")

    app.mount("/", StaticFiles(directory=static))
    return app
