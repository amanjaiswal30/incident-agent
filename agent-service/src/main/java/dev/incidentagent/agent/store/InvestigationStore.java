package dev.incidentagent.agent.store;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Diagnosis;
import dev.incidentagent.agent.llm.Tokens;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * What is known about each investigation: its result, every step, and what it cost. {@link JobQueue} and
 * {@link FollowUpStore} use the same table.
 */
@Repository
public class InvestigationStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public InvestigationStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public BigDecimal spentSince(Duration period) {
        return jdbc.sql("""
                SELECT coalesce(sum(cost_usd), 0) FROM investigation WHERE started_at > now() - make_interval(secs => :seconds)
                """).param("seconds", period.toSeconds()).query(BigDecimal.class).single();
    }

    /** Investigations that taught a lesson keep their row but lose their steps, which hold the copied logs. */
    public void deleteOlderThan(Duration age) {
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

    public void addStep(UUID id, String kind, String name, String evidenceId, String request, String response, long latencyMs) {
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
    static String storable(String text) {
        return text == null ? null : text.replace("\u0000", "");
    }

    /** Adds one model call. The cost is null if the price isn't known, and stays null for the whole run. */
    public void addUsage(UUID id, Tokens tokens, BigDecimal cost) {
        jdbc.sql("""
                UPDATE investigation SET input_tokens = input_tokens + :input, output_tokens = output_tokens + :output,
                    cache_read_tokens = cache_read_tokens + :read, cache_write_tokens = cache_write_tokens + :write,
                    cost_usd = coalesce(cost_usd, 0) + CAST(:cost AS numeric)
                WHERE id = :id
                """)
                .param("input", tokens.input()).param("output", tokens.output()).param("read", tokens.cacheRead())
                .param("write", tokens.cacheWrite()).param("cost", cost, java.sql.Types.NUMERIC).param("id", id).update();
    }

    /** Shown while the investigation still runs. Empty takes the mark away, for a new attempt. */
    public void degraded(UUID id, Collection<String> down) {
        jdbc.sql("UPDATE investigation SET degraded = :down WHERE id = :id")
                .param("down", down.isEmpty() ? null : String.join(", ", down), java.sql.Types.VARCHAR).param("id", id).update();
    }

    public Optional<Investigation> find(UUID id) {
        return jdbc.sql("SELECT * FROM investigation WHERE id = :id").param("id", id).query(investigation()).optional();
    }

    /** @param evaluations only those, only the others, or both if null */
    public List<Investigation> latest(Boolean evaluations) {
        return jdbc.sql("""
                SELECT * FROM investigation WHERE CAST(:evaluations AS boolean) IS NULL
                    OR coalesce(CAST(options ->> 'proposeActions' AS boolean), true) <> CAST(:evaluations AS boolean)
                ORDER BY started_at DESC LIMIT 50
                """).param("evaluations", evaluations, java.sql.Types.BOOLEAN).query(investigation()).list();
    }

    /** Compared with a known answer, by an evaluation or after a practice fault. Returns false if there is no such run. */
    public boolean score(UUID id, Score score) {
        return jdbc.sql("UPDATE investigation SET score = CAST(:score AS jsonb) WHERE id = :id AND finished_at IS NOT NULL")
                .param("score", json.writeValueAsString(score)).param("id", id).update() == 1;
    }

    public List<InvestigationStep> steps(UUID id) {
        return jdbc.sql("SELECT * FROM step WHERE investigation_id = :id ORDER BY seq").param("id", id)
                .query((row, n) -> new InvestigationStep(row.getInt("seq"), row.getString("kind"), row.getString("name"),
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
                    row.getString("degraded"), !json.readValue(row.getString("options"), InvestigationOptions.class).proposeActions());
        };
    }
}
