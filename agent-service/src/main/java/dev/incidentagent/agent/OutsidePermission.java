package dev.incidentagent.agent;

import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Asks a person before an investigation uses a model outside this machine, because everything it reads is
 * then sent there. The request goes to the gateway, so it needs the approver token like any other approval.
 */
@Component
class OutsidePermission {

    static final String TOOL = "use_outside_model";
    private static final Duration LIMIT = Duration.ofMinutes(15);

    private final ToolBox gateway;
    private final AgentProperties properties;
    private final Duration interval;

    @Autowired
    OutsidePermission(ToolBox gateway, AgentProperties properties) {
        this(gateway, properties, Duration.ofSeconds(2));
    }

    OutsidePermission(ToolBox gateway, AgentProperties properties, Duration interval) {
        this.gateway = gateway;
        this.properties = properties;
        this.interval = interval;
    }

    /** Waits for the decision. Returns null if permission was given, otherwise the reason it was not. */
    String await(UUID investigation) {
        var args = Map.<String, Object>of("destination", properties.modelHost(), "model", properties.modelName());
        var meta = Map.<String, Object>of("investigationId", investigation.toString());
        var deadline = Instant.now().plus(LIMIT);
        while (Instant.now().isBefore(deadline)) {
            try {
                // The gateway returns the same request each time, with its current state.
                var answer = gateway.call(TOOL, args, meta);
                if (answer.isError()) return answer.text();
                if (answer.text().startsWith("ALREADY_EXECUTED")) return null;
                if (answer.text().startsWith("ALREADY_REJECTED")) return "A person declined to use " + properties.modelHost();
                if (answer.text().startsWith("ALREADY_EXPIRED")) return "Nobody gave permission in time";
                if (answer.text().startsWith("ALREADY_FAILED")) return "The permission could not be recorded";
            } catch (ToolCallException e) {
                // The gateway may be restarting. No answer is never a yes, so keep waiting.
            }
            try {
                Thread.sleep(interval.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "Stopped while waiting for permission";
            }
        }
        return "Nobody gave permission in time";
    }
}
