package dev.incidentagent.demo.worker.consumer;

import dev.incidentagent.demo.worker.OrderWorkerApplication;
import dev.incidentagent.demo.worker.order.OrderParser;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads one record after the other. A record that fails is tried again without end, on purpose: that keeps the order
 * of the records, and it makes one broken record block its partition.
 */
@Component
class OrderListener {

    private static final Logger log = LoggerFactory.getLogger(OrderListener.class);

    private final OrderParser parser;
    private final OrderProcessor processor;
    private final FailedRecords failedRecords;
    private final KafkaTemplate<String, String> kafka;
    private final MeterRegistry metrics;

    OrderListener(OrderParser parser, OrderProcessor processor, FailedRecords failedRecords,
            KafkaTemplate<String, String> kafka, MeterRegistry metrics) {
        this.parser = parser;
        this.processor = processor;
        this.failedRecords = failedRecords;
        this.kafka = kafka;
        this.metrics = metrics;
    }

    @KafkaListener(topics = "${app.topic}")
    void onOrder(ConsumerRecord<String, String> record) throws Exception {
        // MDC values become top-level fields in the JSON log line.
        try (var topic = MDC.putCloseable("topic", record.topic());
                var partition = MDC.putCloseable("partition", String.valueOf(record.partition()));
                var offset = MDC.putCloseable("offset", String.valueOf(record.offset()))) {
            if (failedRecords.takeSkip(record.partition(), record.offset())) {
                kafka.send(OrderWorkerApplication.DEAD_LETTER_TOPIC, record.key(), record.value())
                        .get(10, TimeUnit.SECONDS);
                failedRecords.succeeded(record.partition());
                log.warn("Record skipped by an operator and copied to {}", OrderWorkerApplication.DEAD_LETTER_TOPIC);
                return;
            }
            var timer = Timer.start(metrics);
            String outcome = "error";
            try {
                processor.process(parser.parse(record.value()));
                outcome = "success";
                failedRecords.succeeded(record.partition());
            } catch (Throwable e) { // Includes OutOfMemoryError, which must be visible in the log.
                failedRecords.failed(record.partition(), record.offset());
                log.error("Order processing failed: {}", describe(e));
                throw e;
            } finally {
                timer.stop(metrics.timer("order.processing", "outcome", outcome));
            }
        }
    }

    /** Includes the root cause, because Spring's outer message often hides it. */
    private static String describe(Throwable e) {
        var root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String text = e.getClass().getSimpleName() + ": " + firstLine(e.getMessage());
        return root == e ? text : text + " | caused by " + root.getClass().getSimpleName() + ": " + firstLine(root.getMessage());
    }

    private static String firstLine(String message) {
        return message == null ? "no message" : message.lines().limit(2).reduce((a, b) -> a + " " + b).orElse("");
    }
}
