package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;

public record Limits(@Positive int maxToolCalls, @Positive int maxTokens, @NotNull Duration maxDuration,
        @NotNull Duration localMaxDuration, @Positive int maxResultLength, @PositiveOrZero int maxRejections,
        @Positive int extraTurns, @PositiveOrZero int toolRetries) {
}
