package dev.incidentagent.demo.api.order;

import java.math.BigDecimal;

/** An amount with its currency. */
public record Money(BigDecimal value, String currency) {
}
