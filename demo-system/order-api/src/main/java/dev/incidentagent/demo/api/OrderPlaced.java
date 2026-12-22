package dev.incidentagent.demo.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * The event published to Kafka.
 *
 * @param amount a number in event version 1, a {@link Money} in version 2
 */
public record OrderPlaced(UUID orderId, String customerId, Object amount, String paymentRef, Instant placedAt) {

    public record Money(BigDecimal value, String currency) {
    }
}
