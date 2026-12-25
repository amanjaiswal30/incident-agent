package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;

public record PermissionSettings(@NotNull Duration poll, @NotNull Duration maxWait) {
}
