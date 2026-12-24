package dev.incidentagent.agent;

import dev.incidentagent.agent.Investigator.Outcome;
import java.math.BigDecimal;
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

    private final JdbcClient jdbc;
    private final JsonMapper json;

    InvestigationStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Returns false if this alert is already being investigated. */
    boolean start(UUID id, Alert alert, String alertKey, Strategy strategy, String model, boolean needsPermission) {
        try {
            jdbc.sql("""
                    INSERT INTO investigation (id, alert, alert_key, strategy, status, model, prompt_version)
                    VALUES (:id, CAST(:alert AS jsonb), :key, :strategy, :status, :model, :version)
                    """)
                    .param("id", id).param("alert", json.writeValueAsString(alert)).param("key", alertKey)
                    .param("strategy", strategy.name()).param("model", model)
                    .param("status", needsPermission ? "WAITING_FOR_PERMISSION" : "RUNNING").param("version", Prompts.VERSION)
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    void addStep(UUID id, int seq, String kind, String name, String evidenceId, String request, String response,
            long latencyMs) {
        jdbc.sql("""
                INSERT INTO step (investigation_id, seq, kind, name, evidence_id, request, response, latency_ms)
                VALUES (:id, :seq, :kind, :name, :evidence, :request, :response, :latency)
                """)
                .param("id", id).param("seq", seq).param("kind", kind).param("name", name)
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

    void finish(UUID id, Outcome outcome) {
        jdbc.sql("""
                UPDATE investigation SET status = :status, diagnosis = CAST(:diagnosis AS jsonb), failure = :failure,
                    tool_calls = :calls, finished_at = now()
                WHERE id = :id
                """)
                .param("status", outcome.diagnosis().status().name())
                .param("diagnosis", storable(json.writeValueAsString(outcome.diagnosis())))
                .param("failure", outcome.problem(), java.sql.Types.VARCHAR)
                .param("calls", outcome.toolCalls()).param("id", id).update();
    }

    /** Permission was given. The clock starts now, so waiting for a person doesn't count as investigation time. */
    void permitted(UUID id) {
        jdbc.sql("UPDATE investigation SET status = 'RUNNING', started_at = now() WHERE id = :id").param("id", id).update();
    }

    void decline(UUID id, String reason) {
        end(id, "DECLINED", reason);
    }

    void fail(UUID id, String reason) {
        end(id, "FAILED", reason);
    }

    private void end(UUID id, String status, String reason) {
        jdbc.sql("UPDATE investigation SET status = :status, failure = :reason, finished_at = now() WHERE id = :id")
                .param("status", status).param("reason", storable(reason)).param("id", id).update();
    }

    int failInterrupted() {
        return jdbc.sql("""
                UPDATE investigation SET status = 'FAILED', failure = 'agent-service restarted', finished_at = now()
                WHERE status IN ('RUNNING', 'WAITING_FOR_PERMISSION')
                """).update();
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
