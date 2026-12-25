package dev.incidentagent.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

/** What to check for one alert, in order. From agent-service/config/runbooks.yml. */
public record Runbook(@NotBlank String alert, @Valid @NotEmpty List<RunbookStep> steps) {

    /**
     * The step to begin with, counted from 0: the first one that covers a cause people confirmed for this alert.
     *
     * @param faultTypes confirmed causes, most frequent first
     */
    public int startFor(List<String> faultTypes) {
        for (String faultType : faultTypes) {
            for (int i = 0; i < steps.size(); i++) {
                if (steps.get(i).causes().contains(faultType)) return i;
            }
        }
        return 0;
    }

    /** Leaves out every step that can show this cause. Null if no step is left. */
    Runbook withoutCause(String cause) {
        var left = steps.stream().filter(step -> !step.causes().contains(cause)).toList();
        return left.isEmpty() ? null : new Runbook(alert, left);
    }

    /** Only the names. The details of a step come with its results, so the model isn't sent text it doesn't need yet. */
    public String outline() {
        var text = new StringBuilder("Runbook for ").append(alert).append(":");
        for (int i = 0; i < steps.size(); i++) text.append("\n").append(i + 1).append(". ").append(steps.get(i).name());
        return text.toString();
    }
}
