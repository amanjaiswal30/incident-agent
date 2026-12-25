package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;

/**
 * After an approved action.
 *
 * @param stableFor how long the alert must stay clear
 * @param verifyFor how long the action has to make it clear
 * @param maxRounds investigations per incident, the first one included
 */
public record FollowUpSettings(@NotNull Duration poll, @NotNull Duration stableFor, @NotNull Duration verifyFor,
        @Positive int maxRounds) {
}
