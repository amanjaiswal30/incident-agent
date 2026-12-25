package dev.incidentagent.demo.api.order;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

/** What a customer sends. */
public record OrderRequest(@NotBlank String customerId, @NotNull @Positive BigDecimal amount) {
}
