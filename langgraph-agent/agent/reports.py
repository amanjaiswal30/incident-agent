"""Numbers over many investigations, for the pages Analytics and Evaluation report. The queries are the ones of agent-service, so the
two versions can be compared number by number."""
import re
from decimal import Decimal

from .gateway import ALL_SOURCES, SOURCES, is_unavailable
from .store import moment

MAX_DAYS, MAX_RESULT = 365, 160

# Every query starts from the same investigations, so the numbers on one page always agree.
RUNS = """
WITH run AS (
    SELECT *, extract(epoch FROM finished_at - started_at)::float8 AS seconds FROM investigation
    WHERE created_at > now() - make_interval(days => %(days)s)
      AND coalesce(CAST(options ->> 'proposeActions' AS boolean), true) <> %(evaluations)s
)"""
QUERIES = {
    "totals": """
        SELECT count(*) AS runs, count(finished_at) AS finished,
               count(*) FILTER (WHERE status = 'DIAGNOSED') AS diagnosed,
               count(*) FILTER (WHERE status = 'INSUFFICIENT_EVIDENCE') AS "notEnough",
               count(*) FILTER (WHERE status = 'FAILED') AS failed,
               count(*) FILTER (WHERE follow_up = 'RESOLVED') AS resolved,
               count(*) FILTER (WHERE degraded IS NOT NULL) AS degraded,
               coalesce(sum(cost_usd), 0) AS cost,
               count(*) FILTER (WHERE cost_usd IS NULL AND input_tokens > 0) AS "unknownCost",
               coalesce(sum(input_tokens), 0) AS input, coalesce(sum(cache_read_tokens), 0) AS cached,
               coalesce(sum(output_tokens), 0) AS output,
               percentile_cont(0.5) WITHIN GROUP (ORDER BY seconds) FILTER (WHERE input_tokens > 0) AS "medianSeconds",
               percentile_cont(0.95) WITHIN GROUP (ORDER BY seconds) FILTER (WHERE input_tokens > 0) AS "slowSeconds",
               count(*) FILTER (WHERE input_tokens > 0) AS "withModel",
               (SELECT count(*) FROM lesson l JOIN run r ON r.id = l.investigation_id) AS judged,
               (SELECT count(*) FROM lesson l JOIN run r ON r.id = l.investigation_id WHERE l.correct) AS "judgedRight",
               count(score) AS scored, count(*) FILTER (WHERE CAST(score ->> 'correct' AS boolean)) AS "scoredRight"
        FROM run""",
    "periods": """
        SELECT to_char(date_trunc(%(unit)s, created_at AT TIME ZONE %(zone)s), 'YYYY-MM-DD"T"HH24:MI') AS start,
               count(*) AS runs, coalesce(sum(cost_usd), 0) AS cost, coalesce(sum(input_tokens + output_tokens), 0) AS tokens
        FROM run GROUP BY 1 ORDER BY 1""",
    "modelCalls": """
        , call AS (
            SELECT row_number() OVER (PARTITION BY s.investigation_id ORDER BY s.seq) AS nth, s.latency_ms,
                   regexp_match(s.request, '(\\d+) input tokens \\((\\d+) from the cache\\), (\\d+) output') AS n
            FROM step s JOIN run ON run.id = s.investigation_id WHERE s.kind = 'MODEL_CALL'
        )
        SELECT nth, count(*) AS runs, round(avg(CAST(n[1] AS int))) AS input, round(avg(CAST(n[2] AS int))) AS cached,
               round(avg(CAST(n[3] AS int))) AS output, round(avg(latency_ms)) AS ms
        FROM call WHERE n IS NOT NULL GROUP BY nth ORDER BY nth LIMIT 20""",
    "tools": """
        SELECT s.name, count(*) AS calls, round(avg(length(s.response))) AS characters, round(avg(s.latency_ms)) AS ms,
               count(*) FILTER (WHERE s.response LIKE 'UNAVAILABLE: %%') AS unanswered,
               count(*) FILTER (WHERE EXISTS (SELECT FROM jsonb_array_elements(
                   CASE jsonb_typeof(run.diagnosis -> 'evidence') WHEN 'array' THEN run.diagnosis -> 'evidence' ELSE '[]' END) e
                   WHERE e ->> 'id' = s.evidence_id)) AS proof
        FROM step s JOIN run ON run.id = s.investigation_id WHERE s.kind = 'TOOL_CALL'
        GROUP BY s.name ORDER BY sum(length(s.response)) DESC NULLS LAST""",
    "causes": """
        SELECT coalesce(diagnosis ->> 'faultType', status) AS cause, count(*) AS runs
        FROM run WHERE finished_at IS NOT NULL GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 12""",
    # Different settings are different experiments, so they are never added up.
    "versions": """
        SELECT model, prompt_version AS version, strategy, count(*) AS runs, count(DISTINCT score ->> 'case') AS cases,
               count(*) FILTER (WHERE CAST(score ->> 'correct' AS boolean)) AS "right",
               count(*) FILTER (WHERE CAST(score ->> 'confidentlyWrong' AS boolean)) AS "confidentlyWrong",
               CASE WHEN count(cost_usd) = count(*) THEN sum(cost_usd) END AS cost,
               to_char(max(created_at) AT TIME ZONE %(zone)s, 'YYYY-MM-DD HH24:MI') AS latest
        FROM run WHERE score IS NOT NULL GROUP BY 1, 2, 3 ORDER BY max(created_at) DESC LIMIT 20"""}


def plain(row: dict) -> dict:
    """Postgres' exact numbers as JSON numbers."""
    return {name: float(value) if isinstance(value, Decimal) else value for name, value in row.items()}


def analytics(store, daily_limit: float, days: int, evaluations: bool, zone: str) -> dict:
    """`zone` is the reader's time zone, because a day starts at midnight there."""
    values = {"days": days, "evaluations": evaluations, "zone": zone, "unit": "hour" if days == 1 else "day"}
    result = {name: [plain(row) for row in store.rows(RUNS + query, **values)] for name, query in QUERIES.items()}
    return {**result, "totals": result["totals"][0], "spentToday": float(store.spent_today()), "dailyLimit": daily_limit or None}


def evaluation_reports(store) -> list:
    """One for each time evals/run.py ran, the newest first. It fills in while that runs."""
    rows = store.rows("""
        SELECT score -> 'report' ->> 'id' AS id, max(model) AS model, max(prompt_version) AS version, min(created_at) AS at,
               count(*) AS finished, count(*) FILTER (WHERE CAST(score ->> 'correct' AS boolean)) AS correct,
               CAST(max(score ->> 'report') AS jsonb) AS settings
        FROM investigation WHERE score -> 'report' ->> 'id' IS NOT NULL
        GROUP BY 1 ORDER BY min(created_at) DESC LIMIT 50""")
    return [{**row, "at": moment(row["at"])} for row in rows]


def evaluation_runs(store, report: str) -> list:
    return [plain(row) for row in store.rows("""
        SELECT CAST(id AS text) AS id, strategy, status, failure, input_tokens AS "inputTokens", cache_read_tokens AS "cachedTokens",
               output_tokens AS "outputTokens", tool_calls AS "toolCalls", cost_usd AS cost,
               CAST(extract(epoch FROM finished_at - started_at) AS float8) AS seconds, diagnosis, score
        FROM investigation WHERE score -> 'report' ->> 'id' = %(id)s ORDER BY created_at""", id=report)]


def coverage(steps: list) -> dict:
    """What an investigation looked at, made from its steps, and which sources no check used."""
    checks, reason = [], ""
    for step in steps:
        if step["kind"] in ("RUNBOOK", "THOUGHT"):
            reason = step["request"] if step["kind"] == "RUNBOOK" else step["response"]
        elif step["kind"] == "MODEL_CALL":
            reason = ""  # Whatever follows was the model's own choice, until the next runbook step.
        elif step["kind"] == "TOOL_CALL":
            text = re.sub(r"\s+", " ", (step["response"] or "").strip())
            checks.append({"evidenceId": step["evidenceId"], "source": SOURCES.get(step["name"], step["name"]), "tool": step["name"],
                           "arguments": step["request"], "reason": reason, "answered": not is_unavailable(text),
                           "result": text if len(text) <= MAX_RESULT else text[:MAX_RESULT] + "...", "latencyMs": step["latencyMs"]})
    asked = {check["source"] for check in checks}
    return {"checks": checks, "notAsked": [source for source in ALL_SOURCES if source not in asked]}
