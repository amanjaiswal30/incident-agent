package dev.incidentagent.gateway;

import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.ToolResult;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Decides what happens to a tool call. It looks only at the tool and its arguments, never at the model's
 * reasons, because text from logs and messages can influence what a model says.
 */
@Component
class ToolPolicy {

    private static final Logger log = LoggerFactory.getLogger(ToolPolicy.class);

    private final ToolBox toolsServer;
    private final GatewayProperties properties;
    private final KillSwitch killSwitch;
    private final Approvals approvals;

    ToolPolicy(ToolBox toolsServer, GatewayProperties properties, KillSwitch killSwitch, Approvals approvals) {
        this.toolsServer = toolsServer;
        this.properties = properties;
        this.killSwitch = killSwitch;
        this.approvals = approvals;
    }

    ToolResult handle(String tool, boolean readOnly, boolean inside, Map<String, Object> arguments, Map<String, Object> meta) {
        var args = arguments == null ? Map.<String, Object>of() : arguments;
        if (tool.equals(OutsideModel.NAME) || properties.writeTools().contains(tool)) return requestApproval(tool, args, meta);
        if (!readOnly) return refuse(tool, "it is not on the list of allowed tools");
        if (!inside) return requestApproval(tool, args, meta);
        try {
            return toolsServer.call(tool, args, Map.of());
        } catch (ToolCallException e) {
            return new ToolResult(e.getMessage(), true);
        }
    }

    private ToolResult requestApproval(String tool, Map<String, Object> args, Map<String, Object> meta) {
        Object investigation = meta == null ? null : meta.get("investigationId");
        if (investigation == null) return refuse(tool, "the call does not say which investigation it belongs to");
        if (killSwitch.isOn()) return refuse(tool, "the kill switch is on");
        var approval = approvals.request(investigation.toString(), tool, args);
        log.info("{} needs approval {}", tool, approval.id());
        boolean expired = approval.status().equals("PENDING") && approval.expiresAt().isBefore(Instant.now());
        return new ToolResult("%s approvalId=%s expires=%s".formatted(
                expired ? "ALREADY_EXPIRED"
                        : approval.status().equals("PENDING") ? "PENDING_APPROVAL" : "ALREADY_" + approval.status(),
                approval.id(), approval.expiresAt()), false);
    }

    private static ToolResult refuse(String tool, String reason) {
        log.warn("Refused {}: {}", tool, reason);
        return new ToolResult("REFUSED: " + tool + " was not run because " + reason, true);
    }
}
