package dev.incidentagent.tools.config;

import jakarta.validation.constraints.NotBlank;

public record Metric(@NotBlank String name, @NotBlank String description, @NotBlank String query) {
}
