package dev.incidentagent.tools.read;

import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** For the agent itself, not for the model. */
@Component
class AlertTools {

    private final TelemetrySwitch telemetry;

    AlertTools(TelemetrySwitch telemetry) {
        this.telemetry = telemetry;
    }

    /** For the agent itself, to see whether an action helped. It isn't offered to the model. */
    @McpTool(name = "check_alert", annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false,
            openWorldHint = false), description = "Show whether an alert is firing now.")
    String checkAlert(@McpToolParam(description = "Alert name") String alert) {
        return "alert=%s state=%s".formatted(alert, telemetry.current().firing(alert)
                .map(firing -> firing ? "firing" : "clear").orElse("unknown"));
    }
}
