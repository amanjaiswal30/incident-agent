package dev.incidentagent.demo.worker.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.incidentagent.demo.worker.order.InvalidOrderException;
import dev.incidentagent.demo.worker.order.Order;
import dev.incidentagent.demo.worker.order.OrderParser;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

class OrderListenerTest {

    private static final String BROKEN = "{\"orderId\": \"broken\", \"amount\": ";

    private final OrderProcessor processor = mock(OrderProcessor.class);
    private final FailedRecords failedRecords = new FailedRecords();
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final OrderListener listener = new OrderListener(new OrderParser(JsonMapper.builder().build()),
            processor, failedRecords, kafka, new SimpleMeterRegistry());

    @Test
    void processesAValidOrder() throws Exception {
        listener.onOrder(record("""
                {"orderId":"6f1c1d5e-7f0b-4b7e-9f55-0d5a3e0f9a11","customerId":"customer-1",
                 "amount":12.50,"paymentRef":"pay-1","placedAt":"2027-01-01T10:00:00Z"}"""));

        verify(processor).process(new Order(UUID.fromString("6f1c1d5e-7f0b-4b7e-9f55-0d5a3e0f9a11"),
                "customer-1", new BigDecimal("12.50"), "pay-1", Instant.parse("2027-01-01T10:00:00Z")));
    }

    @Test
    void rethrowsAMalformedOrderSoTheOffsetIsNotCommitted() {
        assertThatThrownBy(() -> listener.onOrder(record(BROKEN)))
                .isInstanceOf(InvalidOrderException.class)
                .hasMessageStartingWith("Cannot parse order payload");

        verify(processor, never()).process(any());
        assertThat(MDC.get("offset")).isNull();
    }

    @Test
    void rejectsAnAmountSentAsAnObject() {
        assertThatThrownBy(() -> listener.onOrder(record("""
                {"orderId":"6f1c1d5e-7f0b-4b7e-9f55-0d5a3e0f9a11","amount":{"value":1,"currency":"EUR"}}""")))
                .isInstanceOf(InvalidOrderException.class);
    }

    @Test
    void skipsOnlyTheRecordThatIsFailing() throws Exception {
        when(kafka.send(anyString(), any(), any())).thenReturn(CompletableFuture.completedFuture(null));
        assertThatThrownBy(() -> listener.onOrder(record(BROKEN))).isInstanceOf(InvalidOrderException.class);

        assertThat(failedRecords.requestSkip(1, 4811L)).isFalse();
        assertThat(failedRecords.requestSkip(1, 4812L)).isTrue();
        listener.onOrder(record(BROKEN));

        verify(kafka).send("orders.dlq", "customer-1", BROKEN);
        assertThat(failedRecords.requestSkip(1, 4812L)).isFalse();
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("orders", 1, 4812L, "customer-1", value);
    }
}
