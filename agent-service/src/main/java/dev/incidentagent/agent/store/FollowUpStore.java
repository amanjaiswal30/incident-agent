package dev.incidentagent.agent.store;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Diagnosis;
import dev.incidentagent.agent.investigation.EarlierRound;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Investigations whose proposed action a person still has to decide on, or whose effect is being checked. Several
 * rounds can belong to one incident.
 */
@Repository
public class FollowUpStore {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public FollowUpStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<OpenFollowUp> openFollowUps() {
        return jdbc.sql("""
                SELECT *, coalesce(incident_id, id) AS incident FROM investigation
                WHERE follow_up IN ('WAITING_FOR_APPROVAL', 'VERIFYING') ORDER BY follow_up_at
                """).query((row, n) -> {
                    var clear = row.getObject("clear_since", OffsetDateTime.class);
                    return new OpenFollowUp(row.getObject("id", UUID.class), row.getObject("incident", UUID.class), row.getInt("round"),
                            json.readValue(row.getString("alert"), Alert.class), json.readValue(row.getString("diagnosis"), Diagnosis.class),
                            FollowUpState.valueOf(row.getString("follow_up")), row.getObject("follow_up_at", OffsetDateTime.class).toInstant(),
                            clear == null ? null : clear.toInstant());
                }).list();
    }

    public void followUp(UUID id, FollowUpState state) {
        jdbc.sql("UPDATE investigation SET follow_up = :state, follow_up_at = now(), clear_since = NULL WHERE id = :id")
                .param("state", state.name()).param("id", id).update();
    }

    public void clearSince(UUID id, Instant since) {
        jdbc.sql("UPDATE investigation SET clear_since = CAST(:since AS timestamptz) WHERE id = :id")
                .param("since", since == null ? null : since.toString(), java.sql.Types.VARCHAR).param("id", id).update();
    }

    /** Ends this round and queues the next one in a single statement, so a crash can't lose the incident in between. */
    public void nextRound(UUID id, UUID next) {
        try {
            jdbc.sql("""
                    WITH ended AS (UPDATE investigation SET follow_up = 'NOT_RESOLVED', follow_up_at = now()
                        WHERE id = :id AND follow_up = 'VERIFYING' RETURNING *)
                    INSERT INTO investigation (id, alert, alert_key, strategy, status, model, prompt_version, options, incident_id, round)
                    SELECT :next, alert, alert_key, strategy, 'QUEUED', model, prompt_version, options, coalesce(incident_id, id), round + 1
                    FROM ended
                    """).param("id", id).param("next", next).update();
        } catch (DuplicateKeyException e) {
            followUp(id, FollowUpState.NOT_RESOLVED); // Another investigation of this alert is running already.
        }
    }

    /** Earlier rounds of an incident whose action ran without success. */
    public List<EarlierRound> failedRounds(UUID incident) {
        return jdbc.sql("""
                SELECT round, diagnosis FROM investigation
                WHERE (id = :incident OR incident_id = :incident) AND follow_up = 'NOT_RESOLVED' ORDER BY round
                """).param("incident", incident)
                .query((row, n) -> new EarlierRound(row.getInt("round"), json.readValue(row.getString("diagnosis"), Diagnosis.class))).list();
    }
}
