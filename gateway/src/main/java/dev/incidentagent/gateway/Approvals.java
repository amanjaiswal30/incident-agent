package dev.incidentagent.gateway;

import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Holds writes until a person decides. Status goes PENDING -> APPROVED -> EXECUTED, FAILED or UNKNOWN,
 * or PENDING -> REJECTED. Each step is one conditional UPDATE, so two clicks can't run an action twice.
 */
@Component
class Approvals {

    record Approval(UUID id, String investigationId, String tool, String args, String argsHash, String status,
            String decidedBy, String result, Instant expiresAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(Approvals.class);
    private static final RowMapper<Approval> ROW = (row, n) -> new Approval(row.getObject("id", UUID.class),
            row.getString("investigation_id"), row.getString("tool"), row.getString("args"), row.getString("args_hash"),
            row.getString("status"), row.getString("decided_by"), row.getString("result"),
            row.getObject("expires_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ToolBox toolsServer;
    private final KillSwitch killSwitch;
    private final GatewayProperties properties;
    private final MeterRegistry metrics;

    Approvals(JdbcClient jdbc, JsonMapper json, ToolBox toolsServer, KillSwitch killSwitch,
            GatewayProperties properties, MeterRegistry metrics) {
        this.metrics = metrics;
        this.jdbc = jdbc;
        this.json = json;
        this.toolsServer = toolsServer;
        this.killSwitch = killSwitch;
        this.properties = properties;
    }

    /**
     * Asking twice for the same action in one investigation returns the first request. For a page, the same team is
     * enough: one incident pages a team once, whatever the text says.
     */
    Approval request(String investigationId, String tool, Map<String, Object> args) {
        String text = json.writeValueAsString(new TreeMap<>(args));
        String hash = hash(tool, text);
        var id = UUID.randomUUID();
        int added = jdbc.sql("""
                INSERT INTO approval (id, investigation_id, tool, args, args_hash, status, expires_at)
                VALUES (:id, :investigation, :tool, :args, :hash, 'PENDING', :expires)
                ON CONFLICT DO NOTHING
                """)
                .param("id", id).param("investigation", investigationId).param("tool", tool)
                .param("args", text).param("hash", hash)
                .param("expires", OffsetDateTime.now(ZoneOffset.UTC).plus(properties.approvalTtl())).update();
        if (added == 1) {
            log.info("{} needs approval {}", tool, id);
            metrics.counter("gateway.tool.calls", "tool", tool, "outcome", "held").increment();
        }
        return jdbc.sql("""
                SELECT * FROM approval WHERE investigation_id = :investigation AND (args_hash = :hash
                    OR tool = 'page_team' AND :tool = 'page_team' AND CAST(args AS json) ->> 'team' = :team)
                """).param("investigation", investigationId).param("hash", hash).param("tool", tool)
                .param("team", String.valueOf(args.get("team"))).query(ROW).single();
    }

    /** Approves and runs the action. Empty if it was already decided or has expired. */
    Optional<Approval> approve(UUID id, String person) {
        if (killSwitch.isOn()) throw new IllegalStateException("The kill switch is on");
        var claimed = decide(id, person, "APPROVED");
        if (claimed.isEmpty()) {
            // Someone may have turned it on in between. The database checks once more while it claims the action.
            if (killSwitch.isOn()) throw new IllegalStateException("The kill switch is on");
            return claimed;
        }
        var approval = claimed.get();
        if (!hash(approval.tool(), approval.args()).equals(approval.argsHash())) {
            return Optional.of(finish(id, "FAILED", "The arguments changed after the request was made"));
        }
        if (approval.tool().equals(OutsideModel.NAME)) return Optional.of(finish(id, "EXECUTED", "Permission given"));
        try {
            var args = json.readValue(approval.args(), new TypeReference<Map<String, Object>>() { });
            var result = toolsServer.call(approval.tool(), args, Map.of());
            return Optional.of(finish(id, result.isError() ? "FAILED" : "EXECUTED", result.text()));
        } catch (ToolCallException e) {
            // It may have run. A person has to look; repeating it could do harm.
            return Optional.of(finish(id, "UNKNOWN", e.getMessage()));
        }
    }

    Optional<Approval> reject(UUID id, String person) {
        return decide(id, person, "REJECTED");
    }

    List<Approval> latest() {
        return jdbc.sql("""
                SELECT id, investigation_id, tool, args, args_hash, decided_by, result, expires_at,
                       CASE WHEN status = 'PENDING' AND expires_at <= now() THEN 'EXPIRED' ELSE status END AS status
                FROM approval ORDER BY created_at DESC LIMIT 50
                """).query(ROW).list();
    }

    private Optional<Approval> decide(UUID id, String person, String status) {
        return jdbc.sql("""
                UPDATE approval SET status = :status, decided_by = :person, decided_at = now()
                WHERE id = :id AND status = 'PENDING' AND expires_at > now()
                  AND (:status <> 'APPROVED' OR NOT (SELECT is_on FROM kill_switch)) RETURNING *
                """).param("status", status).param("person", person).param("id", id).query(ROW).optional();
    }

    /** The gateway stopped between the approval and the result, so nobody knows whether the action ran. */
    @Scheduled(fixedDelay = 30, timeUnit = TimeUnit.SECONDS)
    void markStuck() {
        int count = jdbc.sql("""
                UPDATE approval SET status = 'UNKNOWN',
                    result = 'The gateway stopped while this action ran. Check by hand whether it happened.'
                WHERE status = 'APPROVED' AND coalesce(decided_at, created_at) < now() - make_interval(secs => :seconds)
                """).param("seconds", properties.stuckAfter().toSeconds()).update();
        if (count > 0) log.error("{} approved actions have no result. Check by hand whether they happened", count);
    }

    private Approval finish(UUID id, String status, String result) {
        log.info("Approval {} ended as {}", id, status);
        return jdbc.sql("UPDATE approval SET status = :status, result = :result WHERE id = :id RETURNING *")
                .param("status", status).param("result", result).param("id", id).query(ROW).single();
    }

    static String hash(String tool, String args) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((tool + "\n" + args).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
