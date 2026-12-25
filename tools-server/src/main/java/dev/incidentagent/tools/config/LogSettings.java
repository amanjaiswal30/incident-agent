package dev.incidentagent.tools.config;

import jakarta.validation.constraints.Positive;

public record LogSettings(@Positive int tailBytes, @Positive int maxKinds, @Positive int maxLineLength) {
}
