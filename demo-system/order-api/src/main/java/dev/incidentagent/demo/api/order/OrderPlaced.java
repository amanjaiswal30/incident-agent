package dev.incidentagent.demo.api.order;

import java.time.Instant;
import java.util.UUID;

/**
 * The event published to Kafka.
 *
 * @param amount a number in event version 1, a {@link Money} in version 2
 */
public record OrderPlaced(UUID orderId, String customerId, Object amount, String paymentRef, Instant placedAt) {

}
