package dev.incidentagent.demo.api;

import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

@RestController
class OrderController {

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final String topic;

    OrderController(KafkaTemplate<String, String> kafka, JsonMapper json, @Value("${app.topic}") String topic) {
        this.kafka = kafka;
        this.json = json;
        this.topic = topic;
    }

    /** Responds 202 only once Kafka has acknowledged the record. */
    @PostMapping("/orders")
    CompletableFuture<ResponseEntity<OrderPlaced>> place(@Valid @RequestBody OrderRequest request) {
        var order = new OrderPlaced(UUID.randomUUID(), request.customerId(), request.amount(), Instant.now());
        // Keyed by customer, so one customer's orders stay in sequence on one partition.
        return kafka.send(topic, order.customerId(), json.writeValueAsString(order))
                .thenApply(sent -> ResponseEntity.accepted().body(order));
    }
}
