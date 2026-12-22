package dev.incidentagent.demo.worker;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

record Order(UUID orderId, String customerId, BigDecimal amount, String paymentRef, Instant placedAt) {
}
