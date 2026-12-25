package dev.incidentagent.gateway.approval;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.util.List;
import java.util.Map;

/**
 * A request the gateway answers itself: may this investigation use a model outside this machine? Approving it
 * only records the permission. The agent asks before it reads or sends anything.
 */
public final class OutsideModel {

    public static final String NAME = "use_outside_model";

    private OutsideModel() {
    }

    public static Tool tool() {
        var schema = Map.<String, Object>of("type", "object", "required", List.of("destination", "model"),
                "properties", Map.of("destination", Map.of("type", "string"), "model", Map.of("type", "string")));
        return new Tool(NAME, null, "Ask a person whether this investigation may use a model outside this machine.",
                schema, null, new ToolAnnotations(null, false, false, true, true, null), null, null);
    }
}
