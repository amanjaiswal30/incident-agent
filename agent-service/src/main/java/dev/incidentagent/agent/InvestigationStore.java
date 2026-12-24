package dev.incidentagent.agent;

import dev.incidentagent.agent.Investigator.Outcome;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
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
            int cacheWriteTokens, int outputTokens, BigDecimal costUsd, int toolCalls, Instant startedAt, Instant finishedAt) {
    }

    record Step(int seq, String kind, String name, String evidenceId, String request, String response, int latencyMs,
            Instant createdAt) {
    }

    /** @param proposeActions false for evaluations */
    record Options(boolean useKnowledge, boolean useLessons, boolean proposeActions) {
    }

    /** @param attempt 1 for the first try */
    record Job(UUID id, Alert alert, Strategy strategy, Options options, int attempt) {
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
                        AND status NOT IN ('FAILED', 'DECLINED') AND finished_at > now() - make_interval(secs => :repeat))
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
                RETURNING id, alert, strategy, options, attempts
                """).param("worker", worker).param("lease", lease.toSeconds())
                .query((row, n) -> new Job(row.getObject("id", UUID.class), json.readValue(row.getString("alert"), Alert.class),
                        Strategy.valueOf(row.getString("strategy")), json.readValue(row.getString("options"), Options.class),
                        row.getInt("attempts"))).optional();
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

    /** Returns false if the worker lost this run to another one, whose result then counts. */
    boolean finish(UUID id, String worker, Outcome outcome) {
        return jdbc.sql("""
                UPDATE investigation SET status = :status, diagnosis = CAST(:diagnosis AS jsonb), failure = :failure,
                    tool_calls = :calls, finished_at = now()
                WHERE id = :id AND leased_by = :worker AND status = 'RUNNING'
                """)
                .param("status", outcome.diagnosis().status().name())
                .param("diagnosis", storable(json.writeValueAsString(outcome.diagnosis())))
                .param("failure", outcome.problem(), java.sql.Types.VARCHAR)
                .param("calls", outcome.toolCalls()).param("id", id).param("worker", worker).update() == 1;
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

    List<Investigation> latest() {
        return jdbc.sql("SELECT * FROM investigation ORDER BY started_at DESC LIMIT 50").query(investigation()).list();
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
                    finished == null ? null : finished.toInstant());
        };
    }
}
