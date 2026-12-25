package dev.incidentagent.gateway.policy;

import dev.incidentagent.gateway.approval.Approvals;
import dev.incidentagent.gateway.approval.KillSwitch;
import dev.incidentagent.gateway.approval.OutsideModel;
import dev.incidentagent.gateway.config.GatewayProperties;
import dev.incidentagent.gateway.config.OutsidePolicy;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.ToolResult;
import dev.incidentagent.mcp.Unavailable;
import dev.incidentagent.team.Teams;
import io.micrometer.core.instrument.MeterRegistry;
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
public class ToolPolicy {

    private static final Logger log = LoggerFactory.getLogger(ToolPolicy.class);

    private final ToolBox toolsServer;
    private final GatewayProperties properties;
    private final KillSwitch killSwitch;
    private final Approvals approvals;
    private final Redactor redactor;
    private final MeterRegistry metrics;
    private final Teams teams;

    public ToolPolicy(ToolBox toolsServer, GatewayProperties properties, KillSwitch killSwitch, Approvals approvals,
            Redactor redactor, MeterRegistry metrics, Teams teams) {
        this.teams = teams;
        this.toolsServer = toolsServer;
        this.properties = properties;
        this.killSwitch = killSwitch;
        this.approvals = approvals;
        this.redactor = redactor;
        this.metrics = metrics;
    }

    public ToolResult handle(String tool, boolean readOnly, boolean inside, Map<String, Object> arguments, Map<String, Object> meta) {
        var args = arguments == null ? Map.<String, Object>of() : arguments;
        boolean leaves = tool.equals(OutsideModel.NAME) && !trusted(args) || readOnly && !inside;
        if (leaves && properties.outside() == OutsidePolicy.NEVER) return refuse(tool, "gateway/config/gateway.yml says that nothing may leave this machine");
        if (tool.equals(OutsideModel.NAME) || properties.writeTools().contains(tool)) return requestApproval(tool, args, meta);
        if (!readOnly) return refuse(tool, "it is not on the list of allowed tools");
        if (!inside) return requestApproval(tool, args, meta);
        try {
            var result = toolsServer.call(tool, args, Map.of());
            count(tool, result.isError() ? "error" : "ok");
            return new ToolResult(redactor.clean(result.text()), result.isError());
        } catch (ToolCallException e) {
            count(tool, "unreachable");
            return new ToolResult(Unavailable.answer(Unavailable.TOOLS_SERVER, e.getMessage()), true);
        }
    }

    private ToolResult requestApproval(String tool, Map<String, Object> args, Map<String, Object> meta) {
        Object investigation = meta == null ? null : meta.get("investigationId");
        if (investigation == null) return refuse(tool, "the call does not say which investigation it belongs to");
        if (killSwitch.isOn()) return refuse(tool, "the kill switch is on");
        String allowedBy = null;
        if (tool.equals(OutsideModel.NAME) && trusted(args)) allowedBy = "gateway/config/gateway.yml";
        if (tool.equals(Teams.TOOL)) {
            var team = teams.find(String.valueOf(args.get("team")));
            if (!teams.enabled() || team.isEmpty()) return refuse(tool, "config/teams.yml has no such team, or paging is off");
            if (!team.get().approval()) allowedBy = "config/teams.yml";
        }
        var approval = approvals.request(investigation.toString(), tool, args);
        if (allowedBy != null && approval.status().equals("PENDING")) {
            // Written down like any other approval, so it is visible who allowed it: the file.
            approval = approvals.approve(approval.id(), allowedBy).orElse(approval);
            count(tool, "automatic");
        }
        boolean expired = approval.status().equals("PENDING") && approval.expiresAt().isBefore(Instant.now());
        return new ToolResult("%s approvalId=%s expires=%s".formatted(
                expired ? "ALREADY_EXPIRED"
                        : approval.status().equals("PENDING") ? "PENDING_APPROVAL" : "ALREADY_" + approval.status(),
                approval.id(), approval.expiresAt()), false);
    }

    /** The whole host name has to match, so llm.mycompany.com.evil.example is not trusted. */
    private boolean trusted(Map<String, Object> args) {
        return properties.trustedDestinations().contains(String.valueOf(args.get("destination")));
    }

    private void count(String tool, String outcome) {
        metrics.counter("gateway.tool.calls", "tool", tool, "outcome", outcome).increment();
    }

    private ToolResult refuse(String tool, String reason) {
        count(tool, "refused");
        log.warn("Refused {}: {}", tool, reason);
        return new ToolResult("REFUSED: " + tool + " was not run because " + reason, true);
    }
}
