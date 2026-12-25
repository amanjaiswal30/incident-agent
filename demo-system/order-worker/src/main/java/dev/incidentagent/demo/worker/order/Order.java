package dev.incidentagent.demo.worker.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** An order as it travels over Kafka. */
public record Order(UUID orderId, String customerId, BigDecimal amount, String paymentRef, Instant placedAt) {
}
