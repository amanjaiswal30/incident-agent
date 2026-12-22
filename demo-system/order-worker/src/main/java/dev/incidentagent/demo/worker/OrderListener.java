package dev.incidentagent.demo.worker;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class OrderListener {

    private static final Logger log = LoggerFactory.getLogger(OrderListener.class);

    private final OrderParser parser;
    private final OrderStore store;

    OrderListener(OrderParser parser, OrderStore store) {
        this.parser = parser;
        this.store = store;
    }

    @KafkaListener(topics = "${app.topic}")
    void onOrder(ConsumerRecord<String, String> record) {
        // MDC values become top-level fields in the JSON log line.
        try (var topic = MDC.putCloseable("topic", record.topic());
                var partition = MDC.putCloseable("partition", String.valueOf(record.partition()));
                var offset = MDC.putCloseable("offset", String.valueOf(record.offset()))) {
            try {
                store.save(parser.parse(record.value()));
                log.debug("Order processed");
            } catch (RuntimeException e) {
                log.error("Order processing failed: {}", e.getMessage());
                throw e;
            }
        }
    }
}
