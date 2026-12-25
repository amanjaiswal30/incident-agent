package dev.incidentagent.tools.read;

import static dev.incidentagent.tools.read.ToolText.unavailable;

import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import dev.incidentagent.tools.telemetry.data.DatabaseSession;
import dev.incidentagent.tools.telemetry.data.DatabaseState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.stereotype.Component;

/** Looks into Postgres: who waits for what, how tables are read, which indexes exist. */
@Component
class DatabaseTools {

    private final TelemetrySwitch telemetry;

    DatabaseTools(TelemetrySwitch telemetry) {
        this.telemetry = telemetry;
    }

    @McpTool(name = "inspect_database", annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false,
            openWorldHint = false),
            description = "Show Postgres sessions (identical idle ones as one line, with the longest time), what each one is waiting for, how tables are read, and which indexes exist.")
    String inspectDatabase() {
        DatabaseState db;
        try {
            db = telemetry.current().database();
        } catch (RuntimeException e) {
            return unavailable("Postgres", e);
        }
        var out = new StringBuilder("sessions:\n");
        // A pool keeps many identical idle connections. One line with a count says as much as ten.
        var idle = new LinkedHashMap<DatabaseSession, List<DatabaseSession>>();
        for (var s : db.sessions()) {
            if (s.state() != null && s.state().equals("idle") && s.blockedBy().isEmpty()) {
                idle.computeIfAbsent(new DatabaseSession(0, s.application(), s.user(), s.state(), s.waitingOn(), 0, "", s.query()),
                        key -> new ArrayList<>()).add(s);
            } else {
                out.append("pid=%d ".formatted(s.pid())).append(describe(s, s.seconds()));
            }
        }
        idle.forEach((kind, sessions) -> out.append("sessions=%d ".formatted(sessions.size()))
                .append(describe(kind, sessions.stream().mapToLong(DatabaseSession::seconds).max().orElse(0))));
        if (db.sessions().isEmpty()) out.append("none\n");
        out.append("tables (counts since the database started):\n");
        for (var t : db.tables()) {
            out.append("table=%s sequential_scans=%d rows_read_by_sequential_scans=%d index_scans=%d live_rows=%d\n"
                    .formatted(t.table(), t.sequentialScans(), t.rowsReadBySequentialScans(), t.indexScans(), t.liveRows()));
        }
        out.append("indexes:\n");
        db.indexes().forEach(index -> out.append(index).append("\n"));
        return out.toString();
    }

    private static String describe(DatabaseSession s, long seconds) {
        return "user=%s app=%s state=%s waiting_on=%s seconds=%d blocked_by=%s query=%s\n".formatted(s.user(),
                s.application(), s.state(), s.waitingOn(), seconds, s.blockedBy().isEmpty() ? "none" : s.blockedBy(), s.query());
    }
}
