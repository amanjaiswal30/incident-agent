package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotBlank;
import java.util.Map;

/** One call of a read tool that the configuration asks for. */
public record ToolCheck(@NotBlank String tool, Map<String, Object> args) {

    public ToolCheck {
        args = args == null ? Map.of() : args;
    }
}
