package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;

/**
 * How investigations wait and run.
 *
 * @param workers investigations at the same time
 * @param maxWaiting beyond this, new alerts are answered with 503
 * @param maxAttempts how often a run is tried again after a crash
 * @param lease how long a worker owns a run without a sign of life
 * @param poll how often an idle worker looks for work
 * @param shutdownWait how long a stop waits for running investigations
 */
public record QueueSettings(@Positive int workers, @Positive int maxWaiting, @Positive int maxAttempts,
        @NotNull Duration lease, @NotNull Duration poll, @NotNull Duration shutdownWait) {
}
