package dev.incidentagent.tools.read;

import static dev.incidentagent.tools.read.ToolText.clock;
import static dev.incidentagent.tools.read.ToolText.unavailable;

import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import dev.incidentagent.tools.telemetry.data.Change;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.stereotype.Component;

/** Lists deploys and configuration changes. */
@Component
class ChangeTools {

    private final TelemetrySwitch telemetry;

    ChangeTools(TelemetrySwitch telemetry) {
        this.telemetry = telemetry;
    }

    @McpTool(name = "list_changes", annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false,
            openWorldHint = false),
            description = "List recent deploys and configuration changes, newest first. Most changes are harmless.")
    String listChanges() {
        List<Change> changes;
        try {
            changes = new ArrayList<>(telemetry.current().changes());
        } catch (RuntimeException e) {
            return unavailable("The change history", e);
        }
        if (changes.isEmpty()) return "No recorded changes.";
        Collections.reverse(changes);
        return changes.stream().map(c -> "%s id=%s service=%s %s%s".formatted(clock(c.time()), c.id(), c.service(),
                        c.summary(), c.setting() == null ? "" : " (%s: %s -> %s)".formatted(c.setting(),
                                c.oldValue() == null ? "default" : c.oldValue(),
                                c.newValue() == null ? "default" : c.newValue())))
                .collect(Collectors.joining("\n")) + "\n";
    }
}
