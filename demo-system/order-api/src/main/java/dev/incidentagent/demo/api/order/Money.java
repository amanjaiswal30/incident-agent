package dev.incidentagent.demo.api.order;

import java.math.BigDecimal;

public record Money(BigDecimal value, String currency) {
}
