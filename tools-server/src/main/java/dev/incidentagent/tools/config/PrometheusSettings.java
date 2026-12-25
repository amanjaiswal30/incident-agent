package dev.incidentagent.tools.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;

/** Where Prometheus is, and how closely spaced the values are. */
public record PrometheusSettings(@NotBlank String url, @NotNull Duration step, @NotNull Duration timeout) {
}
