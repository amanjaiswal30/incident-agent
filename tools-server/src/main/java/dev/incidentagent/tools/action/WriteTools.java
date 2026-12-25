package dev.incidentagent.tools.action;

import dev.incidentagent.tools.change.ChangeLog;
import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Tools that change the system. Only the gateway can reach this server, and it asks a person first. */
@Component
class WriteTools {

    private final TelemetrySwitch telemetry;
    private final ServiceControl control;
    private final ChangeLog changeLog;
    private final Pager pager;

    WriteTools(TelemetrySwitch telemetry, ServiceControl control, ChangeLog changeLog, Pager pager) {
        this.pager = pager;
        this.telemetry = telemetry;
        this.control = control;
        this.changeLog = changeLog;
    }

    @McpTool(name = "skip_to_dlq", description = """
            Move past the record that is blocking a partition, after copying it to the dead-letter topic. \
            Later records with the same key are then processed without it.""")
    String skipToDlq(@McpToolParam(description = "Partition number") int partition,
            @McpToolParam(description = "Offset of the failing record") long offset) {
        requireLive();
        return control.skipRecord(partition, offset);
    }

    @McpTool(name = "restart_service", description = "Restart one service.")
    String restartService(@McpToolParam(description = "Service name") String service) {
        requireLive();
        return control.restart(service);
    }

    @McpTool(name = "rollback_change", description = "Undo one change from list_changes, then restart its service.")
    String rollbackChange(@McpToolParam(description = "Change ID, such as chg-1a2b3c") String changeId) {
        requireLive();
        var change = changeLog.rollBack(changeId);
        return "Rolled back " + changeId + ". " + control.restart(change.service());
    }

    @McpTool(name = "page_team", description = "Send a page to one team. config/teams.yml says how each team is reached.")
    String pageTeam(@McpToolParam(description = "Team name") String team, @McpToolParam(description = "One line") String title,
            @McpToolParam(description = "Cause and evidence") String message) {
        requireLive();
        return pager.send(team, title, message);
    }

    private void requireLive() {
        if (!telemetry.isLive()) throw new IllegalStateException("Actions are not available on recorded data");
    }
}
