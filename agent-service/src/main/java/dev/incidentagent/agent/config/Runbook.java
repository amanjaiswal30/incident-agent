package dev.incidentagent.agent.config;

import dev.incidentagent.agent.investigation.KnownCause;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

/** What to check for one alert, in order. From agent-service/config/runbooks.yml. */
public record Runbook(@NotBlank String alert, @Valid @NotEmpty List<RunbookStep> steps) {

    /**
     * The step to begin with: the first one that covers the most frequent cause people confirmed for this alert, or
     * the first step if there is none.
     */
    public int startFor(List<KnownCause> known) {
        for (var incident : known) {
            for (int i = 0; i < steps.size(); i++) {
                if (steps.get(i).causes().contains(incident.faultType())) return i;
            }
        }
        return 0;
    }

    /** Only the names. The details of a step come with its results, so the model isn't sent text it doesn't need yet. */
    public String outline() {
        var text = new StringBuilder("Runbook for ").append(alert).append(":");
        for (int i = 0; i < steps.size(); i++) text.append("\n").append(i + 1).append(". ").append(steps.get(i).name());
        return text.toString();
    }
}
