package dev.incidentagent.demo.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** The event published to Kafka. */
public record OrderPlaced(UUID orderId, String customerId, BigDecimal amount, Instant placedAt) {
}
