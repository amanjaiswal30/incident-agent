package dev.incidentagent.agent.queue;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Asks a person before an investigation uses a model outside this machine, because everything it reads is
 * then sent there. The request goes to the gateway, so it needs the approver token like any other approval.
 */
@Component
class OutsidePermission {

    static final String TOOL = "use_outside_model";

    private static final PermissionDecision NOT_YET = new PermissionDecision(PermissionAnswer.NOT_YET, null);

    private final ToolBox gateway;
    private final AgentProperties properties;

    OutsidePermission(ToolBox gateway, AgentProperties properties) {
        this.gateway = gateway;
        this.properties = properties;
    }

    /**
     * Asks once; the gateway returns the same request each time, with its current state. The request names the model
     * and its address, so a permission is worth nothing after a change to another model.
     */
    PermissionDecision check(UUID investigation) {
        String host = properties.model().host();
        try {
            var answer = gateway.call(TOOL, Map.of("destination", host, "model", properties.model().name()),
                    Map.of("investigationId", investigation.toString()));
            if (answer.isError()) return no(answer.text());
            String state = answer.text().split(" ", 2)[0];
            return switch (state) {
                case "ALREADY_EXECUTED" -> new PermissionDecision(PermissionAnswer.YES, null);
                case "PENDING_APPROVAL", "ALREADY_APPROVED" -> NOT_YET;
                case "ALREADY_REJECTED" -> no("A person declined to use " + host);
                case "ALREADY_EXPIRED" -> no("Nobody gave permission in time");
                default -> no("The permission could not be recorded: " + state);
            };
        } catch (ToolCallException e) {
            // The gateway may be restarting. No answer is never a yes.
            return NOT_YET;
        }
    }

    private static PermissionDecision no(String reason) {
        return new PermissionDecision(PermissionAnswer.NO, reason);
    }
}
