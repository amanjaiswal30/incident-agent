package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;

/**
 * Waiting for a person to allow a model outside this machine.
 *
 * @param poll how often to look for the answer
 * @param maxWait after this time the answer counts as no
 */
public record PermissionSettings(@NotNull Duration poll, @NotNull Duration maxWait) {
}
