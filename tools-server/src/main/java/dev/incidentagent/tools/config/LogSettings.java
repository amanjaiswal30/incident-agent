package dev.incidentagent.tools.config;

import jakarta.validation.constraints.Positive;

/** How much of the log files a search reads and returns. */
public record LogSettings(@Positive int tailBytes, @Positive int maxKinds, @Positive int maxLineLength) {
}
