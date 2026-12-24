package dev.incidentagent.agent;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The state of each source. In the database, so several copies of this service send one notice and not one each. */
@Repository
class SourceStore {

    /** @param downSince null while the source answers */
    record State(String source, Instant downSince, String reason, Instant checkedAt) {
    }

    /** @param noticeId null if nobody was told */
    record Outage(Instant since, UUID noticeId) {
    }

    record Due(String source, String reason, Instant since, UUID noticeId) {
    }

    private final JdbcClient jdbc;

    SourceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void down(String source, String reason) {
        jdbc.sql("""
                INSERT INTO source_status (source, reason, down_since) VALUES (:source, :reason, now())
                ON CONFLICT (source) DO UPDATE SET reason = :reason, checked_at = now(),
                    down_since = coalesce(source_status.down_since, now())
                """).param("source", source).param("reason", reason).update();
    }

    /** Returns the outage that ends with this, to exactly one caller. */
    Optional<Outage> up(String source) {
        jdbc.sql("INSERT INTO source_status (source) VALUES (:source) ON CONFLICT (source) DO UPDATE SET checked_at = now()")
                .param("source", source).update();
        return jdbc.sql("""
                WITH was AS (SELECT * FROM source_status WHERE source = :source AND down_since IS NOT NULL FOR UPDATE)
                UPDATE source_status s SET down_since = NULL, reason = NULL, notice_id = NULL, notice_sent = false
                FROM was WHERE s.source = was.source
                RETURNING was.down_since AS since, CASE WHEN was.notice_sent THEN was.notice_id END AS notice
                """).param("source", source)
                .query((row, n) -> new Outage(row.getObject("since", OffsetDateTime.class).toInstant(), row.getObject("notice", UUID.class)))
                .optional();
    }

    /**
     * Sources that have been down for the given time and that nobody was told about. The ID stays the same until the
     * notice is sent, so a second try, or another copy, can't send it twice.
     */
    List<Due> due(Duration after, String except) {
        jdbc.sql("""
                UPDATE source_status SET notice_id = :id
                WHERE down_since <= now() - make_interval(secs => :after) AND notice_id IS NULL AND source <> :except
                """).param("id", UUID.randomUUID()).param("after", after.toSeconds()).param("except", except).update();
        return jdbc.sql("""
                SELECT source, reason, down_since, notice_id FROM source_status
                WHERE down_since IS NOT NULL AND notice_id IS NOT NULL AND NOT notice_sent ORDER BY source
                """).query((row, n) -> new Due(row.getString("source"), row.getString("reason"),
                row.getObject("down_since", OffsetDateTime.class).toInstant(), row.getObject("notice_id", UUID.class))).list();
    }

    void forget(String source) {
        jdbc.sql("DELETE FROM source_status WHERE source = :source").param("source", source).update();
    }

    void sent(UUID noticeId) {
        jdbc.sql("UPDATE source_status SET notice_sent = true WHERE notice_id = :id").param("id", noticeId).update();
    }

    List<State> all() {
        return jdbc.sql("SELECT * FROM source_status ORDER BY source").query((row, n) -> {
            var since = row.getObject("down_since", OffsetDateTime.class);
            return new State(row.getString("source"), since == null ? null : since.toInstant(), row.getString("reason"),
                    row.getObject("checked_at", OffsetDateTime.class).toInstant());
        }).list();
    }
}
