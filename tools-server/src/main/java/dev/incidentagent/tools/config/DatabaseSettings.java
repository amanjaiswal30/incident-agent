package dev.incidentagent.tools.config;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import java.util.List;

/** @param hiddenUsers and hiddenApplications: whose sessions aren't shown */
public record DatabaseSettings(@NotEmpty List<String> tables, @Positive int maxSessions, @NotEmpty List<String> hiddenUsers,
        @NotEmpty List<String> hiddenApplications) {
}
