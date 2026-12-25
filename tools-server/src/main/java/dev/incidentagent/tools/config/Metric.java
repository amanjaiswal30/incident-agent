package dev.incidentagent.tools.config;

import jakarta.validation.constraints.NotBlank;

/**
 * A metric the model can ask for by name.
 *
 * @param query the PromQL behind it. The model never writes PromQL
 */
public record Metric(@NotBlank String name, @NotBlank String description, @NotBlank String query) {
}
