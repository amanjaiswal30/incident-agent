package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;

/** US dollars per million tokens. */
public record ModelPrice(@NotBlank String model, @NotNull @PositiveOrZero BigDecimal input,
        @NotNull @PositiveOrZero BigDecimal cachedInput, @NotNull @PositiveOrZero BigDecimal cacheWrite,
        @NotNull @PositiveOrZero BigDecimal output) {
}
