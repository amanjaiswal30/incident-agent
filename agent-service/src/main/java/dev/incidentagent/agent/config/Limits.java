package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;

/**
 * What stops an investigation that doesn't end by itself. See agent-service/config/agent.yml for the values.
 *
 * @param maxResultLength characters of one tool result; the rest is cut
 * @param maxRejections how many wrong answers may be corrected
 * @param extraTurns replies allowed beyond the tool calls
 * @param toolRetries repeated calls to a source that doesn't answer
 */
public record Limits(@Positive int maxToolCalls, @Positive int maxTokens, @NotNull Duration maxDuration,
        @NotNull Duration localMaxDuration, @Positive int maxResultLength, @PositiveOrZero int maxRejections,
        @Positive int extraTurns, @PositiveOrZero int toolRetries) {
}
