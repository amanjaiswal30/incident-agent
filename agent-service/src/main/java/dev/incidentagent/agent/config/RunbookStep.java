package dev.incidentagent.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param lookFor how to read the results
 * @param causes  fault types this step can show
 * @param action  what usually fixes it; empty if none of the actions does
 */
public record RunbookStep(@NotBlank String name, @Valid @NotEmpty List<ToolCheck> checks, @NotBlank String lookFor,
        @DefaultValue List<String> causes, @DefaultValue("") String action) {
}
