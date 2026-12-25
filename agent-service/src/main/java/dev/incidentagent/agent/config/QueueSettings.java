package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;

public record QueueSettings(@Positive int workers, @Positive int maxWaiting, @Positive int maxAttempts,
        @NotNull Duration lease, @NotNull Duration poll, @NotNull Duration shutdownWait) {
}
