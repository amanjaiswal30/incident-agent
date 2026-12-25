package dev.incidentagent.tools.telemetry.data;

import java.util.List;

public record DatabaseState(List<DatabaseSession> sessions, List<TableUse> tables, List<String> indexes) {
}
