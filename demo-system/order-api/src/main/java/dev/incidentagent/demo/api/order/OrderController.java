package dev.incidentagent.demo.api.order;

import dev.incidentagent.demo.api.config.ApiProperties;
import dev.incidentagent.demo.api.payment.PaymentClient;
import dev.incidentagent.demo.api.payment.PaymentException;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Takes an order: the payment is authorised first, then the order goes to Kafka. */
@RestController
public class OrderController {

    public static final String TOPIC = "orders";
    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final PaymentClient payments;
    private final ApiProperties properties;

    public OrderController(KafkaTemplate<String, String> kafka, JsonMapper json, PaymentClient payments,
            ApiProperties properties) {
        this.kafka = kafka;
        this.json = json;
        this.payments = payments;
        this.properties = properties;
    }

    /** Responds 202 only once payment is authorized and Kafka has acknowledged the record. */
    @PostMapping("/orders")
    CompletableFuture<ResponseEntity<OrderPlaced>> place(@Valid @RequestBody OrderRequest request) {
        payments.authorize();
        Object amount = properties.eventVersion() == 2
                ? new Money(request.amount(), "EUR") : request.amount();
        var order = new OrderPlaced(UUID.randomUUID(), request.customerId(), amount,
                "pay-" + UUID.randomUUID(), Instant.now());
        // Keyed by customer, so one customer's orders stay in sequence on one partition.
        return kafka.send(TOPIC, order.customerId(), json.writeValueAsString(order))
                .thenApply(sent -> ResponseEntity.accepted().body(order));
    }

    @ExceptionHandler(PaymentException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    void paymentFailed(PaymentException e) {
        log.error("Order rejected: {}", e.getMessage());
    }

    /** Names the root cause, because Spring's outer message only says "Failed to send". */
    @ExceptionHandler(KafkaException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    void notStored(KafkaException e) {
        var root = e.getMostSpecificCause();
        log.error("Order not stored: {}: {}", root.getClass().getSimpleName(), root.getMessage());
    }
}
