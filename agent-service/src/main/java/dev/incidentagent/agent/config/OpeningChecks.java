package dev.incidentagent.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

/** What is collected before the model is asked, for each strategy. */
public record OpeningChecks(@Valid @NotEmpty List<ToolCheck> agent, @Valid @NotEmpty List<ToolCheck> singlePrompt,
        @Valid @NotEmpty List<ToolCheck> script) {
}
