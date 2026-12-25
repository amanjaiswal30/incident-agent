package dev.incidentagent.agent;

import dev.incidentagent.agent.AgentProperties.Call;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** What to check for one alert, in order. From agent-service/config/runbooks.yml. */
public record Runbook(@NotBlank String alert, @Valid @NotEmpty List<Step> steps) {

    /**
     * @param lookFor how to read the results
     * @param causes  fault types this step can show
     * @param action  what usually fixes it; empty if none of the actions does
     */
    public record Step(@NotBlank String name, @Valid @NotEmpty List<Call> checks, @NotBlank String lookFor,
            @DefaultValue List<String> causes, @DefaultValue("") String action) {
    }

    /**
     * The step to begin with: the first one that covers the most frequent cause people confirmed for this alert, or
     * the first step if there is none.
     */
    int startFor(List<Briefing.Known> known) {
        for (var incident : known) {
            for (int i = 0; i < steps.size(); i++) {
                if (steps.get(i).causes().contains(incident.faultType())) return i;
            }
        }
        return 0;
    }

    /** Only the names. The details of a step come with its results, so the model isn't sent text it doesn't need yet. */
    String outline() {
        var text = new StringBuilder("Runbook for ").append(alert).append(":");
        for (int i = 0; i < steps.size(); i++) text.append("\n").append(i + 1).append(". ").append(steps.get(i).name());
        return text.toString();
    }
}
