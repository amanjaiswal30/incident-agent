package dev.incidentagent.agent;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.incidentagent.agent.FollowUps.State;
import dev.incidentagent.agent.Investigator.Outcome;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class InvestigationStore {

    record Investigation(UUID id, Alert alert, String strategy, String status, Diagnosis diagnosis, String failure,
            String model, String promptVersion, int inputTokens, int cacheReadTokens,
            int cacheWriteTokens, int outputTokens, BigDecimal costUsd, int toolCalls, Instant startedAt, Instant finishedAt,
            UUID incident, int round, String followUp, String degraded, boolean evaluation) {
    }

    record Step(int seq, String kind, String name, String evidenceId, String request, String response, int latencyMs,
            Instant createdAt) {
    }

    /**
     * @param proposeActions false for evaluations
     * @param useRunbook     missing in rows of older versions, which means yes
     */
    record Options(boolean useKnowledge, boolean useLessons, boolean proposeActions, Boolean useRunbook) {
        Options {
            useRunbook = useRunbook == null || useRunbook;
        }
    }

    /** An investigation whose action is being decided or checked. Its incident is the ID of the first round. */
    record Open(UUID id, UUID incident, int round, Alert alert, Diagnosis diagnosis, State state, Instant since, Instant clearSince) {
        Diagnosis.Action action() {
            return diagnosis.proposedAction();
        }
    }

    /** @param attempt 1 for the first try */
    record Job(UUID id, Alert alert, Strategy strategy, Options options, int attempt,
            UUID incident, int round) {
    }

    /**
     * All but the first three are only known to evals/run.py.
     *
     * @param confidentlyWrong wrong, with high confidence
     * @param control          a case where naming a fault is wrong
     * @param expected         the known answer
     * @param why              what went wrong
     * @param report           the evaluation this run belongs to: its ID and settings
     */
    record Score(@JsonProperty("case") String name, boolean correct, boolean confidentlyWrong, Boolean evidenceComplete,
            Boolean control, Map<String, Object> expected, String why, Map<String, Object> report) {
    }

    record Waiting(UUID id, Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    InvestigationStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Returns false if this alert is being investigated, or was within the given time. */
    boolean enqueue(UUID id, Alert alert, String alertKey, Strategy strategy, String model, String version,
            Options options, Duration repeatAfter) {
        try {
            return jdbc.sql("""
                    INSERT INTO investigation (id, alert, alert_key, strategy, status, model, prompt_version, options)
                    SELECT :id, CAST(:alert AS jsonb), :key, :strategy, 'QUEUED', :model, :version, CAST(:options AS jsonb)
                    WHERE NOT EXISTS (SELECT FROM investigation WHERE alert_key = :key
                        AND (status NOT IN ('FAILED', 'DECLINED') AND finished_at > now() - make_interval(secs => :repeat)
                             OR follow_up IN ('WAITING_FOR_APPROVAL', 'VERIFYING')))
                    """)
                    .param("id", id).param("alert", json.writeValueAsString(alert)).param("key", alertKey)
                    .param("strategy", strategy.name()).param("model", model).param("version", version)
                    .param("options", json.writeValueAsString(options)).param("repeat", repeatAfter.toSeconds())
                    .update() == 1;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** Takes the oldest queued investigation. SKIP LOCKED lets several workers do this at once without a conflict. */
    Optional<Job> claim(String worker, Duration lease) {
        return jdbc.sql("""
                UPDATE investigation SET status = 'RUNNING', started_at = now(), attempts = attempts + 1,
                    leased_by = :worker, lease_until = now() + make_interval(secs => :lease)
                WHERE id = (SELECT id FROM investigation WHERE status = 'QUEUED' AND finished_at IS NULL
                    ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING id, alert, strategy, options, attempts, coalesce(incident_id, id) AS incident, round
                """).param("worker", worker).param("lease", lease.toSeconds())
                .query((row, n) -> new Job(row.getObject("id", UUID.class), json.readValue(row.getString("alert"), Alert.class),
                        Strategy.valueOf(row.getString("strategy")), json.readValue(row.getString("options"), Options.class),
                        row.getInt("attempts"), row.getObject("incident", UUID.class), row.getInt("round"))).optional();
    }

    void renew(String worker, Duration lease) {
        jdbc.sql("""
                UPDATE investigation SET lease_until = now() + make_interval(secs => :lease)
                WHERE leased_by = :worker AND status = 'RUNNING'
                """).param("lease", lease.toSeconds()).param("worker", worker).update();
    }

    /** Finds runs whose worker is gone. They are tried again, or end if that has happened too often. */
    int recover(int maxAttempts) {
        return jdbc.sql("""
                UPDATE investigation SET leased_by = NULL, lease_until = NULL,
                    status = CASE WHEN attempts < :max THEN 'QUEUED' ELSE 'FAILED' END,
                    failure = CASE WHEN attempts < :max THEN failure ELSE 'The service stopped during every attempt' END,
                    finished_at = CASE WHEN attempts < :max THEN NULL ELSE now() END
                WHERE status = 'RUNNING' AND coalesce(lease_until, '-infinity') < now()
                """).param("max", maxAttempts).update();
    }

    /** A planned stop. It doesn't count as an attempt. */
    int release(String worker) {
        return requeue(worker, null, "QUEUED");
    }

    void awaitPermission(UUID id, String worker) {
        requeue(worker, id, "WAITING_FOR_PERMISSION");
    }

    private int requeue(String worker, UUID id, String status) {
        return jdbc.sql("""
                UPDATE investigation SET status = :status, attempts = attempts - 1, leased_by = NULL, lease_until = NULL
                WHERE leased_by = :worker AND status = 'RUNNING' AND (CAST(:id AS uuid) IS NULL OR id = CAST(:id AS uuid))
                """).param("status", status).param("worker", worker).param("id", id == null ? null : id.toString(),
                java.sql.Types.VARCHAR).update();
    }

    List<Waiting> waitingForPermission() {
        return jdbc.sql("SELECT id, created_at FROM investigation WHERE status = 'WAITING_FOR_PERMISSION' ORDER BY created_at")
                .query((row, n) -> new Waiting(row.getObject("id", UUID.class),
                        row.getObject("created_at", OffsetDateTime.class).toInstant())).list();
    }

    void permitted(UUID id) {
        jdbc.sql("UPDATE investigation SET status = 'QUEUED' WHERE id = :id AND status = 'WAITING_FOR_PERMISSION'")
                .param("id", id).update();
    }

    /** Investigations that haven't started, for whatever reason. */
    int waiting() {
        return jdbc.sql("""
                SELECT count(*) FROM investigation
                WHERE finished_at IS NULL AND status IN ('QUEUED', 'WAITING_FOR_PERMISSION')
                """).query(Integer.class).single();
    }

    BigDecimal spentSince(Duration period) {
        return jdbc.sql("""
                SELECT coalesce(sum(cost_usd), 0) FROM investigation WHERE started_at > now() - make_interval(secs => :seconds)
                """).param("seconds", period.toSeconds()).query(BigDecimal.class).single();
    }

    /** Investigations that taught a lesson keep their row but lose their steps, which hold the copied logs. */
    void deleteOlderThan(Duration age) {
        jdbc.sql("""
                DELETE FROM step USING investigation i
                WHERE step.investigation_id = i.id AND i.finished_at < now() - make_interval(secs => :age)
                """).param("age", age.toSeconds()).update();
        jdbc.sql("""
                DELETE FROM investigation i WHERE i.finished_at < now() - make_interval(secs => :age)
                    AND NOT EXISTS (SELECT FROM lesson l WHERE l.investigation_id = i.id)
                    AND NOT EXISTS (SELECT FROM step s WHERE s.investigation_id = i.id)
                """).param("age", age.toSeconds()).update();
    }

    void addStep(UUID id, String kind, String name, String evidenceId, String request, String response, long latencyMs) {
        jdbc.sql("""
                INSERT INTO step (investigation_id, seq, kind, name, evidence_id, request, response, latency_ms)
                SELECT :id, coalesce(max(seq), 0) + 1, :kind, :name, :evidence, :request, :response, :latency
                FROM step WHERE investigation_id = :id
                """)
                .param("id", id).param("kind", kind).param("name", name)
                .param("evidence", evidenceId, java.sql.Types.VARCHAR)
                .param("request", storable(request), java.sql.Types.VARCHAR)
                .param("response", storable(response), java.sql.Types.VARCHAR).param("latency", (int) latencyMs)
                .update();
    }

    /** Postgres text can't hold NUL characters, and tool results may contain anything. */
    private static String storable(String text) {
        return text == null ? null : text.replace("\u0000", "");
    }

    /** Adds one model call. The cost is null if the price isn't known, and stays null for the whole run. */
    void addUsage(UUID id, Tokens tokens, BigDecimal cost) {
        jdbc.sql("""
                UPDATE investigation SET input_tokens = input_tokens + :input, output_tokens = output_tokens + :output,
                    cache_read_tokens = cache_read_tokens + :read, cache_write_tokens = cache_write_tokens + :write,
                    cost_usd = coalesce(cost_usd, 0) + CAST(:cost AS numeric)
                WHERE id = :id
                """)
                .param("input", tokens.input()).param("output", tokens.output()).param("read", tokens.cacheRead())
                .param("write", tokens.cacheWrite()).param("cost", cost, java.sql.Types.NUMERIC).param("id", id).update();
    }

    List<Open> openFollowUps() {
        return jdbc.sql("""
                SELECT *, coalesce(incident_id, id) AS incident FROM investigation
                WHERE follow_up IN ('WAITING_FOR_APPROVAL', 'VERIFYING') ORDER BY follow_up_at
                """).query((row, n) -> {
                    var clear = row.getObject("clear_since", OffsetDateTime.class);
                    return new Open(row.getObject("id", UUID.class), row.getObject("incident", UUID.class), row.getInt("round"),
                            json.readValue(row.getString("alert"), Alert.class), json.readValue(row.getString("diagnosis"), Diagnosis.class),
                            State.valueOf(row.getString("follow_up")), row.getObject("follow_up_at", OffsetDateTime.class).toInstant(),
                            clear == null ? null : clear.toInstant());
                }).list();
    }

    void followUp(UUID id, State state) {
        jdbc.sql("UPDATE investigation SET follow_up = :state, follow_up_at = now(), clear_since = NULL WHERE id = :id")
                .param("state", state.name()).param("id", id).update();
    }

    void clearSince(UUID id, Instant since) {
        jdbc.sql("UPDATE investigation SET clear_since = CAST(:since AS timestamptz) WHERE id = :id")
                .param("since", since == null ? null : since.toString(), java.sql.Types.VARCHAR).param("id", id).update();
    }

    /** Ends this round and queues the next one in a single statement, so a crash can't lose the incident in between. */
    void nextRound(UUID id, UUID next) {
        try {
            jdbc.sql("""
                    WITH ended AS (UPDATE investigation SET follow_up = 'NOT_RESOLVED', follow_up_at = now()
                        WHERE id = :id AND follow_up = 'VERIFYING' RETURNING *)
                    INSERT INTO investigation (id, alert, alert_key, strategy, status, model, prompt_version, options, incident_id, round)
                    SELECT :next, alert, alert_key, strategy, 'QUEUED', model, prompt_version, options, coalesce(incident_id, id), round + 1
                    FROM ended
                    """).param("id", id).param("next", next).update();
        } catch (DuplicateKeyException e) {
            followUp(id, State.NOT_RESOLVED); // Another investigation of this alert is running already.
        }
    }

    /** Earlier rounds of an incident whose action ran without success. */
    List<Briefing.Round> failedRounds(UUID incident) {
        return jdbc.sql("""
                SELECT round, diagnosis FROM investigation
                WHERE (id = :incident OR incident_id = :incident) AND follow_up = 'NOT_RESOLVED' ORDER BY round
                """).param("incident", incident)
                .query((row, n) -> new Briefing.Round(row.getInt("round"), json.readValue(row.getString("diagnosis"), Diagnosis.class))).list();
    }

    /** Returns false if the worker lost this run to another one, whose result then counts. */
    boolean finish(UUID id, String worker, Outcome outcome, State followUp) {
        return jdbc.sql("""
                UPDATE investigation SET status = :status, diagnosis = CAST(:diagnosis AS jsonb), failure = :failure,
                    tool_calls = :calls, finished_at = now(), follow_up = :followUp, follow_up_at = now()
                WHERE id = :id AND leased_by = :worker AND status = 'RUNNING'
                """)
                .param("status", outcome.diagnosis().status().name())
                .param("diagnosis", storable(json.writeValueAsString(outcome.diagnosis())))
                .param("failure", outcome.problem(), java.sql.Types.VARCHAR)
                .param("followUp", followUp == null ? null : followUp.name(), java.sql.Types.VARCHAR)
                .param("calls", outcome.toolCalls()).param("id", id).param("worker", worker).update() == 1;
    }

    /** Shown while the investigation still runs. Empty takes the mark away, for a new attempt. */
    void degraded(UUID id, Collection<String> down) {
        jdbc.sql("UPDATE investigation SET degraded = :down WHERE id = :id")
                .param("down", down.isEmpty() ? null : String.join(", ", down), java.sql.Types.VARCHAR).param("id", id).update();
    }

    void fail(UUID id, String worker, String reason) {
        jdbc.sql("""
                UPDATE investigation SET status = 'FAILED', failure = :reason, finished_at = now()
                WHERE id = :id AND leased_by = :worker AND status = 'RUNNING'
                """).param("reason", storable(reason)).param("id", id).param("worker", worker).update();
    }

    void decline(UUID id, String reason) {
        jdbc.sql("""
                UPDATE investigation SET status = 'DECLINED', failure = :reason, finished_at = now()
                WHERE id = :id AND finished_at IS NULL
                """).param("reason", storable(reason)).param("id", id).update();
    }

    Optional<Investigation> find(UUID id) {
        return jdbc.sql("SELECT * FROM investigation WHERE id = :id").param("id", id).query(investigation()).optional();
    }

    /** @param evaluations only those, only the others, or both if null */
    List<Investigation> latest(Boolean evaluations) {
        return jdbc.sql("""
                SELECT * FROM investigation WHERE CAST(:evaluations AS boolean) IS NULL
                    OR coalesce(CAST(options ->> 'proposeActions' AS boolean), true) <> CAST(:evaluations AS boolean)
                ORDER BY started_at DESC LIMIT 50
                """).param("evaluations", evaluations, java.sql.Types.BOOLEAN).query(investigation()).list();
    }

    /** Compared with a known answer, by an evaluation or after a practice fault. Returns false if there is no such run. */
    boolean score(UUID id, Score score) {
        return jdbc.sql("UPDATE investigation SET score = CAST(:score AS jsonb) WHERE id = :id AND finished_at IS NOT NULL")
                .param("score", json.writeValueAsString(score)).param("id", id).update() == 1;
    }

    List<Step> steps(UUID id) {
        return jdbc.sql("SELECT * FROM step WHERE investigation_id = :id ORDER BY seq").param("id", id)
                .query((row, n) -> new Step(row.getInt("seq"), row.getString("kind"), row.getString("name"),
                        row.getString("evidence_id"), row.getString("request"), row.getString("response"),
                        row.getInt("latency_ms"), row.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    private RowMapper<Investigation> investigation() {
        return (row, n) -> {
            String diagnosis = row.getString("diagnosis");
            var finished = row.getObject("finished_at", OffsetDateTime.class);
            return new Investigation(row.getObject("id", UUID.class), json.readValue(row.getString("alert"), Alert.class),
                    row.getString("strategy"), row.getString("status"),
                    diagnosis == null ? null : json.readValue(diagnosis, Diagnosis.class), row.getString("failure"),
                    row.getString("model"), row.getString("prompt_version"), row.getInt("input_tokens"),
                    row.getInt("cache_read_tokens"), row.getInt("cache_write_tokens"), row.getInt("output_tokens"),
                    row.getBigDecimal("cost_usd"), row.getInt("tool_calls"),
                    row.getObject("started_at", OffsetDateTime.class).toInstant(),
                    finished == null ? null : finished.toInstant(),
                    row.getObject("incident_id", UUID.class) == null ? row.getObject("id", UUID.class)
                            : row.getObject("incident_id", UUID.class), row.getInt("round"), row.getString("follow_up"),
                    row.getString("degraded"), !json.readValue(row.getString("options"), Options.class).proposeActions());
        };
    }
}
