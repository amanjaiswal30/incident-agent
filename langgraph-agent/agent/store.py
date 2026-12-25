"""Everything in Postgres: the queue, the investigations with their steps, lessons, and the state of the sources.

The tables are the same as those of agent-service but in a schema of their own, "langgraph". LangGraph's checkpoints are there
too: they hold the conversation of a run, while these tables hold what people see.
"""
import json
import uuid
from datetime import datetime

import psycopg
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from psycopg_pool import ConnectionPool

NO_FAULT, MAX_NOTE = "NO_FAULT", 400


def clean(text):
    """Postgres text can't hold NUL characters, and tool results may contain anything."""
    return text.replace("\x00", "") if isinstance(text, str) else text


def moment(value: datetime | None):
    return value.isoformat() if value else None


class Store:
    def __init__(self, url: str, user: str, password: str):
        self.pool = ConnectionPool(url, min_size=1, max_size=12, open=False, kwargs={
            "user": user, "password": password, "row_factory": dict_row, "autocommit": True, "prepare_threshold": 0,
            "options": "-c search_path=langgraph -c timezone=UTC"})

    def rows(self, statement: str, **values) -> list:
        with self.pool.connection() as connection:
            result = connection.execute(statement, values)
            return result.fetchall() if result.description else []

    def change(self, statement: str, **values) -> int:
        with self.pool.connection() as connection:
            return connection.execute(statement, values).rowcount

    # --- the queue ---------------------------------------------------------------------------------------------------

    def enqueue(self, run_id: str, alert: dict, key: str, strategy: str, model: str, version: str, options: dict, repeat_after: float) -> bool:
        """False if this alert is being investigated, or was within the given time."""
        try:
            return self.change("""
                INSERT INTO investigation (id, alert, alert_key, strategy, status, model, prompt_version, options)
                SELECT %(id)s, %(alert)s, %(key)s, %(strategy)s, 'QUEUED', %(model)s, %(version)s, %(options)s
                WHERE NOT EXISTS (SELECT FROM investigation WHERE alert_key = %(key)s
                    AND (status NOT IN ('FAILED', 'DECLINED') AND finished_at > now() - make_interval(secs => %(repeat)s)
                         OR follow_up IN ('WAITING_FOR_APPROVAL', 'VERIFYING')))
                """, id=run_id, alert=Jsonb(alert), key=key, strategy=strategy, model=model, version=version,
                               options=Jsonb(options), repeat=repeat_after) == 1
        except psycopg.errors.UniqueViolation:
            return False

    def claim(self, worker: str, lease: float):
        """Takes the oldest queued investigation. SKIP LOCKED lets several workers do this at once without a conflict."""
        found = self.rows("""
            UPDATE investigation SET status = 'RUNNING', started_at = now(), attempts = attempts + 1,
                leased_by = %(worker)s, lease_until = now() + make_interval(secs => %(lease)s)
            WHERE id = (SELECT id FROM investigation WHERE status = 'QUEUED' AND finished_at IS NULL
                ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)
            RETURNING CAST(id AS text) AS id, alert, strategy, options, attempts, CAST(coalesce(incident_id, id) AS text) AS incident, round
            """, worker=worker, lease=lease)
        return found[0] if found else None

    def renew(self, worker: str, lease: float) -> None:
        self.change("UPDATE investigation SET lease_until = now() + make_interval(secs => %(lease)s) WHERE leased_by = %(worker)s AND status = 'RUNNING'",
                    worker=worker, lease=lease)

    def recover(self, most: int) -> int:
        """Finds runs whose worker is gone. They are tried again, or end if that has happened too often."""
        return self.change("""
            UPDATE investigation SET leased_by = NULL, lease_until = NULL,
                status = CASE WHEN attempts < %(most)s THEN 'QUEUED' ELSE 'FAILED' END,
                failure = CASE WHEN attempts < %(most)s THEN failure ELSE 'The service stopped during every attempt' END,
                finished_at = CASE WHEN attempts < %(most)s THEN NULL ELSE now() END
            WHERE status = 'RUNNING' AND coalesce(lease_until, '-infinity') < now()
            """, most=most)

    def put_back(self, worker: str, status: str = "QUEUED", run_id: str | None = None) -> int:
        """Not a failed attempt: the service stops, or a person has to be asked first."""
        return self.change("""
            UPDATE investigation SET status = %(status)s, attempts = attempts - 1, leased_by = NULL, lease_until = NULL
            WHERE leased_by = %(worker)s AND status = 'RUNNING' AND (%(id)s::uuid IS NULL OR id = %(id)s::uuid)
            """, status=status, worker=worker, id=run_id)

    def waiting_for_permission(self) -> list:
        return self.rows("""SELECT CAST(id AS text) AS id, extract(epoch FROM now() - created_at)::float8 AS age FROM investigation
                            WHERE status = 'WAITING_FOR_PERMISSION' ORDER BY created_at""")

    def permitted(self, run_id: str) -> None:
        self.change("UPDATE investigation SET status = 'QUEUED' WHERE id = %(id)s AND status = 'WAITING_FOR_PERMISSION'", id=run_id)

    def waiting(self) -> int:
        return self.rows("""SELECT count(*) AS n FROM investigation
                            WHERE finished_at IS NULL AND status IN ('QUEUED', 'WAITING_FOR_PERMISSION')""")[0]["n"]

    def finish(self, run_id: str, worker: str, diagnosis: dict, failure, calls: int, follow_up) -> bool:
        """False if the worker lost this run to another one, whose result then counts."""
        return self.change("""
            UPDATE investigation SET status = %(status)s, diagnosis = %(diagnosis)s, failure = %(failure)s, tool_calls = %(calls)s,
                finished_at = now(), follow_up = %(follow_up)s, follow_up_at = now()
            WHERE id = %(id)s AND leased_by = %(worker)s AND status = 'RUNNING'
            """, status=diagnosis["status"], diagnosis=Jsonb(json.loads(json.dumps(diagnosis).replace("\\u0000", ""))),
                           failure=clean(failure), calls=calls, follow_up=follow_up, id=run_id, worker=worker) == 1

    def fail(self, run_id: str, worker: str, reason: str) -> None:
        self.change("""UPDATE investigation SET status = 'FAILED', failure = %(reason)s, finished_at = now()
                       WHERE id = %(id)s AND leased_by = %(worker)s AND status = 'RUNNING'""", reason=clean(reason), id=run_id, worker=worker)

    def decline(self, run_id: str, reason: str) -> None:
        self.change("UPDATE investigation SET status = 'DECLINED', failure = %(reason)s, finished_at = now() WHERE id = %(id)s AND finished_at IS NULL",
                    reason=clean(reason), id=run_id)

    # --- investigations ----------------------------------------------------------------------------------------------

    def add_step(self, run_id: str, kind: str, name: str, evidence_id=None, request="", response="", latency: int = 0) -> None:
        self.change("""
            INSERT INTO step (investigation_id, seq, kind, name, evidence_id, request, response, latency_ms)
            SELECT %(id)s, coalesce(max(seq), 0) + 1, %(kind)s, %(name)s, %(evidence)s, %(request)s, %(response)s, %(latency)s
            FROM step WHERE investigation_id = %(id)s
            """, id=run_id, kind=kind, name=name, evidence=evidence_id, request=clean(request), response=clean(response), latency=latency)

    def add_usage(self, run_id: str, tokens: dict, cost) -> None:
        """Adds one model call at once, so a run that crashes later still shows what it cost."""
        self.change("""
            UPDATE investigation SET input_tokens = input_tokens + %(input)s, output_tokens = output_tokens + %(output)s,
                cache_read_tokens = cache_read_tokens + %(cached)s, cache_write_tokens = cache_write_tokens + %(cache_write)s,
                cost_usd = coalesce(cost_usd, 0) + %(cost)s::numeric WHERE id = %(id)s
            """, id=run_id, cost=cost, **tokens)

    def degraded(self, run_id: str, down: list) -> None:
        self.change("UPDATE investigation SET degraded = %(down)s WHERE id = %(id)s", down=", ".join(down) or None, id=run_id)

    def spent_today(self):
        return self.rows("SELECT coalesce(sum(cost_usd), 0) AS cost FROM investigation WHERE started_at > now() - interval '1 day'")[0]["cost"]

    def find(self, run_id: str):
        found = self.rows("SELECT * FROM investigation WHERE id = %(id)s", id=run_id)
        return investigation(found[0]) if found else None

    def latest(self, evaluations: bool | None) -> list:
        return [investigation(row) for row in self.rows("""
            SELECT * FROM investigation WHERE %(evaluations)s::boolean IS NULL
                OR coalesce(CAST(options ->> 'proposeActions' AS boolean), true) <> %(evaluations)s::boolean
            ORDER BY started_at DESC LIMIT 50""", evaluations=evaluations)]

    def steps(self, run_id: str) -> list:
        return [{"seq": r["seq"], "kind": r["kind"], "name": r["name"], "evidenceId": r["evidence_id"], "request": r["request"],
                 "response": r["response"], "latencyMs": r["latency_ms"], "createdAt": moment(r["created_at"])}
                for r in self.rows("SELECT * FROM step WHERE investigation_id = %(id)s ORDER BY seq", id=run_id)]

    def score(self, run_id: str, score: dict) -> bool:
        return self.change("UPDATE investigation SET score = %(score)s WHERE id = %(id)s AND finished_at IS NOT NULL",
                           score=Jsonb(score), id=run_id) == 1

    def delete_older_than(self, age: float) -> list:
        """Investigations that taught a lesson keep their row but lose their steps. Returns the runs whose steps are gone."""
        gone = self.rows("""WITH old AS (DELETE FROM step USING investigation i WHERE step.investigation_id = i.id
                                AND i.finished_at < now() - make_interval(secs => %(age)s) RETURNING i.id)
                            SELECT DISTINCT CAST(id AS text) AS id FROM old""", age=age)
        self.change("""DELETE FROM investigation i WHERE i.finished_at < now() - make_interval(secs => %(age)s)
                           AND NOT EXISTS (SELECT FROM lesson l WHERE l.investigation_id = i.id)""", age=age)
        return [row["id"] for row in gone]

    # --- after a proposed action -------------------------------------------------------------------------------------

    def open_follow_ups(self) -> list:
        return self.rows("""
            SELECT CAST(id AS text) AS id, CAST(coalesce(incident_id, id) AS text) AS incident, round, alert, diagnosis, follow_up AS state,
                extract(epoch FROM now() - follow_up_at)::float8 AS age, extract(epoch FROM now() - clear_since)::float8 AS clear_for
            FROM investigation WHERE follow_up IN ('WAITING_FOR_APPROVAL', 'VERIFYING') ORDER BY follow_up_at""")

    def recently_settled(self) -> list:
        return [row["id"] for row in self.rows("""SELECT CAST(id AS text) AS id FROM investigation WHERE follow_up IN ('VERIFYING', 'NOT_RESOLVED', 'NOT_VERIFIED')
                                                  AND follow_up_at > now() - interval '1 day'""")]

    def follow_up(self, run_id: str, state: str) -> None:
        self.change("UPDATE investigation SET follow_up = %(state)s, follow_up_at = now(), clear_since = NULL WHERE id = %(id)s", state=state, id=run_id)

    def alert_is_clear(self, run_id: str, clear: bool) -> None:
        """Remembers since when. Empty again as soon as the alert fires."""
        self.change("UPDATE investigation SET clear_since = CASE WHEN %(clear)s THEN coalesce(clear_since, now()) END WHERE id = %(id)s", clear=clear, id=run_id)

    def next_round(self, run_id: str) -> None:
        """Queues another investigation of the same incident. The unique index allows only one that is open."""
        try:
            self.change("""
                INSERT INTO investigation (id, alert, alert_key, strategy, status, model, prompt_version, options, incident_id, round)
                SELECT %(next)s, alert, alert_key, strategy, 'QUEUED', model, prompt_version, options, coalesce(incident_id, id), round + 1
                FROM investigation i WHERE id = %(id)s AND NOT EXISTS (SELECT FROM investigation later
                    WHERE later.incident_id = coalesce(i.incident_id, i.id) AND later.round = i.round + 1)
                """, id=run_id, next=str(uuid.uuid4()))
        except psycopg.errors.UniqueViolation:
            pass  # Another investigation of this alert is running already.

    def failed_rounds(self, incident: str) -> list:
        return self.rows("""SELECT round, diagnosis FROM investigation WHERE (id = %(incident)s OR incident_id = %(incident)s)
                            AND follow_up = 'NOT_RESOLVED' ORDER BY round""", incident=incident)

    # --- lessons -----------------------------------------------------------------------------------------------------

    def save_lesson(self, run: dict, feedback: dict) -> dict:
        actual = answer(feedback["faultType"], feedback.get("component"))
        concluded = answer(run["diagnosis"]["faultType"], run["diagnosis"]["component"]) if run["status"] == "DIAGNOSED" else run["status"]
        self.change("""
            INSERT INTO lesson (investigation_id, alert_name, concluded, actual, correct, note, person)
            VALUES (%(id)s, %(alert)s, %(concluded)s, %(actual)s, %(correct)s, %(note)s, %(person)s)
            ON CONFLICT (investigation_id) DO UPDATE SET actual = excluded.actual, correct = excluded.correct,
                note = excluded.note, person = excluded.person, created_at = now()
            """, id=run["id"], alert=run["alert"]["labels"].get("alertname", "unknown"), concluded=concluded, actual=actual,
                    correct=concluded == actual, note=(feedback.get("note") or "").strip(), person=feedback["person"].strip())
        return {"correct": concluded == actual, "concluded": concluded, "actual": actual}

    def mistakes(self, alert_name: str, most: int) -> list:
        return self.rows("""
            SELECT concluded, actual, count(*) AS times,
                   coalesce((array_agg(note ORDER BY created_at DESC) FILTER (WHERE note <> ''))[1], '') AS note
            FROM lesson WHERE alert_name = %(alert)s AND NOT correct
            GROUP BY concluded, actual ORDER BY times DESC, max(created_at) DESC LIMIT %(most)s""", alert=alert_name, most=most)

    def known_causes(self, alert_name: str, most: int) -> list:
        """Causes that people confirmed, and the action after which the alert cleared."""
        return self.rows("""
            SELECT l.actual, count(*) AS times,
                   coalesce((array_agg(l.note ORDER BY l.created_at DESC) FILTER (WHERE l.note <> ''))[1], '') AS note,
                   (array_agg(i.diagnosis -> 'proposedAction' ->> 'tool' ORDER BY l.created_at DESC)
                       FILTER (WHERE l.correct AND i.follow_up = 'RESOLVED'))[1] AS fixed_by
            FROM lesson l JOIN investigation i ON i.id = l.investigation_id
            WHERE l.alert_name = %(alert)s AND l.actual <> 'NO_FAULT'
            GROUP BY l.actual ORDER BY times DESC, max(l.created_at) DESC LIMIT %(most)s""", alert=alert_name, most=most)

    # --- sources -----------------------------------------------------------------------------------------------------

    def source_down(self, source: str, reason: str) -> None:
        self.change("""
            INSERT INTO source_status (source, reason, down_since) VALUES (%(source)s, %(reason)s, now())
            ON CONFLICT (source) DO UPDATE SET reason = %(reason)s, checked_at = now(), down_since = coalesce(source_status.down_since, now())
            """, source=source, reason=clean(reason))

    def source_up(self, source: str):
        """Returns the outage that ends with this, to exactly one caller."""
        self.change("INSERT INTO source_status (source) VALUES (%(source)s) ON CONFLICT (source) DO UPDATE SET checked_at = now()", source=source)
        ended = self.rows("""
            WITH was AS (SELECT * FROM source_status WHERE source = %(source)s AND down_since IS NOT NULL FOR UPDATE)
            UPDATE source_status s SET down_since = NULL, reason = NULL, notice_id = NULL, notice_sent = false
            FROM was WHERE s.source = was.source
            RETURNING was.down_since AS since, CAST(CASE WHEN was.notice_sent THEN was.notice_id END AS text) AS notice""", source=source)
        return ended[0] if ended else None

    def due_notices(self, after: float, except_source: str) -> list:
        """Sources that are down for the given time and that nobody was told about. The ID stays the same until it is sent."""
        self.change("""UPDATE source_status SET notice_id = %(id)s WHERE down_since <= now() - make_interval(secs => %(after)s)
                       AND notice_id IS NULL AND source <> %(source)s""", id=str(uuid.uuid4()), after=after, source=except_source)
        return self.rows("""SELECT source, reason, down_since AS since, CAST(notice_id AS text) AS notice FROM source_status
                            WHERE down_since IS NOT NULL AND notice_id IS NOT NULL AND NOT notice_sent ORDER BY source""")

    def notice_sent(self, notice: str) -> None:
        self.change("UPDATE source_status SET notice_sent = true WHERE notice_id = %(id)s", id=notice)

    def forget_source(self, source: str) -> None:
        self.change("DELETE FROM source_status WHERE source = %(source)s", source=source)

    def sources(self) -> list:
        return [{"source": r["source"], "downSince": moment(r["down_since"]), "reason": r["reason"], "checkedAt": moment(r["checked_at"])}
                for r in self.rows("SELECT * FROM source_status ORDER BY source")]


def answer(fault: str, component) -> str:
    return NO_FAULT if fault == NO_FAULT else f"{fault} in {component}"


def investigation(row: dict) -> dict:
    """With the names of agent-service's API."""
    diagnosis = row["diagnosis"]
    if diagnosis:
        diagnosis = {"component": None, "faultType": None, "proposedAction": None, "confidence": None, **diagnosis,
                     **{name: diagnosis.get(name) or [] for name in ("evidence", "ruledOut", "notChecked")}}
    return {"id": str(row["id"]), "alert": {"labels": {}, "annotations": {}, **row["alert"]}, "strategy": row["strategy"], "status": row["status"],
            "diagnosis": diagnosis, "failure": row["failure"], "model": row["model"], "promptVersion": row["prompt_version"],
            "inputTokens": row["input_tokens"], "cacheReadTokens": row["cache_read_tokens"], "cacheWriteTokens": row["cache_write_tokens"],
            "outputTokens": row["output_tokens"], "costUsd": None if row["cost_usd"] is None else float(row["cost_usd"]),
            "toolCalls": row["tool_calls"], "startedAt": moment(row["started_at"]), "finishedAt": moment(row["finished_at"]),
            "incident": str(row["incident_id"] or row["id"]), "round": row["round"], "followUp": row["follow_up"],
            "degraded": row["degraded"], "evaluation": not row["options"].get("proposeActions", True)}
