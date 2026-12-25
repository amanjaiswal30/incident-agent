package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotBlank;
import java.util.Map;

public record ToolCheck(@NotBlank String tool, Map<String, Object> args) {

    public ToolCheck {
        args = args == null ? Map.of() : args;
    }
}
