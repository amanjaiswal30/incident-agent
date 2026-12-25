package dev.incidentagent.tools.telemetry.data;

import java.util.List;

/** What Postgres is doing, in one picture. */
public record DatabaseState(List<DatabaseSession> sessions, List<TableUse> tables, List<String> indexes) {
}
