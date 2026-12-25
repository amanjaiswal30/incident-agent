package dev.incidentagent.agent.store;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.InvestigationResult;
import dev.incidentagent.agent.investigation.Strategy;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * The queue of investigations. It is the table <code>investigation</code>: a new alert is a row with the status QUEUED,
 * and a worker takes a row by setting it to RUNNING. A worker must renew its lease, so a crash is noticed and the row
 * goes back into the queue.
 */
@Repository
public class JobQueue {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JobQueue(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Returns false if this alert is being investigated, or was within the given time. */
    public boolean enqueue(UUID id, Alert alert, String alertKey, Strategy strategy, String model, String version,
            InvestigationOptions options, Duration repeatAfter) {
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
    public Optional<Job> claim(String worker, Duration lease) {
        return jdbc.sql("""
                UPDATE investigation SET status = 'RUNNING', started_at = now(), attempts = attempts + 1,
                    leased_by = :worker, lease_until = now() + make_interval(secs => :lease)
                WHERE id = (SELECT id FROM investigation WHERE status = 'QUEUED' AND finished_at IS NULL
                    ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING id, alert, strategy, options, attempts, coalesce(incident_id, id) AS incident, round
                """).param("worker", worker).param("lease", lease.toSeconds())
                .query((row, n) -> new Job(row.getObject("id", UUID.class), json.readValue(row.getString("alert"), Alert.class),
                        Strategy.valueOf(row.getString("strategy")), json.readValue(row.getString("options"), InvestigationOptions.class),
                        row.getInt("attempts"), row.getObject("incident", UUID.class), row.getInt("round"))).optional();
    }

    public void renew(String worker, Duration lease) {
        jdbc.sql("""
                UPDATE investigation SET lease_until = now() + make_interval(secs => :lease)
                WHERE leased_by = :worker AND status = 'RUNNING'
                """).param("lease", lease.toSeconds()).param("worker", worker).update();
    }

    /** Finds runs whose worker is gone. They are tried again, or end if that has happened too often. */
    public int recover(int maxAttempts) {
        return jdbc.sql("""
                UPDATE investigation SET leased_by = NULL, lease_until = NULL,
                    status = CASE WHEN attempts < :max THEN 'QUEUED' ELSE 'FAILED' END,
                    failure = CASE WHEN attempts < :max THEN failure ELSE 'The service stopped during every attempt' END,
                    finished_at = CASE WHEN attempts < :max THEN NULL ELSE now() END
                WHERE status = 'RUNNING' AND coalesce(lease_until, '-infinity') < now()
                """).param("max", maxAttempts).update();
    }

    /** A planned stop. It doesn't count as an attempt. */
    public int release(String worker) {
        return requeue(worker, null, "QUEUED");
    }

    public void awaitPermission(UUID id, String worker) {
        requeue(worker, id, "WAITING_FOR_PERMISSION");
    }

    private int requeue(String worker, UUID id, String status) {
        return jdbc.sql("""
                UPDATE investigation SET status = :status, attempts = attempts - 1, leased_by = NULL, lease_until = NULL
                WHERE leased_by = :worker AND status = 'RUNNING' AND (CAST(:id AS uuid) IS NULL OR id = CAST(:id AS uuid))
                """).param("status", status).param("worker", worker).param("id", id == null ? null : id.toString(),
                java.sql.Types.VARCHAR).update();
    }

    public List<WaitingInvestigation> waitingForPermission() {
        return jdbc.sql("SELECT id, created_at FROM investigation WHERE status = 'WAITING_FOR_PERMISSION' ORDER BY created_at")
                .query((row, n) -> new WaitingInvestigation(row.getObject("id", UUID.class),
                        row.getObject("created_at", OffsetDateTime.class).toInstant())).list();
    }

    public void permitted(UUID id) {
        jdbc.sql("UPDATE investigation SET status = 'QUEUED' WHERE id = :id AND status = 'WAITING_FOR_PERMISSION'")
                .param("id", id).update();
    }

    /** Investigations that haven't started, for whatever reason. */
    public int waiting() {
        return jdbc.sql("""
                SELECT count(*) FROM investigation
                WHERE finished_at IS NULL AND status IN ('QUEUED', 'WAITING_FOR_PERMISSION')
                """).query(Integer.class).single();
    }

    /** Returns false if the worker lost this run to another one, whose result then counts. */
    public boolean finish(UUID id, String worker, InvestigationResult outcome, FollowUpState followUp) {
        return jdbc.sql("""
                UPDATE investigation SET status = :status, diagnosis = CAST(:diagnosis AS jsonb), failure = :failure,
                    tool_calls = :calls, finished_at = now(), follow_up = :followUp, follow_up_at = now()
                WHERE id = :id AND leased_by = :worker AND status = 'RUNNING'
                """)
                .param("status", outcome.diagnosis().status().name())
                .param("diagnosis", InvestigationStore.storable(json.writeValueAsString(outcome.diagnosis())))
                .param("failure", outcome.problem(), java.sql.Types.VARCHAR)
                .param("followUp", followUp == null ? null : followUp.name(), java.sql.Types.VARCHAR)
                .param("calls", outcome.toolCalls()).param("id", id).param("worker", worker).update() == 1;
    }

    public void fail(UUID id, String worker, String reason) {
        jdbc.sql("""
                UPDATE investigation SET status = 'FAILED', failure = :reason, finished_at = now()
                WHERE id = :id AND leased_by = :worker AND status = 'RUNNING'
                """).param("reason", InvestigationStore.storable(reason)).param("id", id).param("worker", worker).update();
    }

    public void decline(UUID id, String reason) {
        jdbc.sql("""
                UPDATE investigation SET status = 'DECLINED', failure = :reason, finished_at = now()
                WHERE id = :id AND finished_at IS NULL
                """).param("reason", InvestigationStore.storable(reason)).param("id", id).update();
    }
}
