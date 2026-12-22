package dev.incidentagent.demo.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import tools.jackson.databind.json.JsonMapper;

class OrderListenerTest {

    private final OrderStore store = mock(OrderStore.class);
    private final OrderListener listener =
            new OrderListener(new OrderParser(JsonMapper.builder().build()), store);

    @Test
    void savesAValidOrder() {
        listener.onOrder(record("""
                {"orderId":"6f1c1d5e-7f0b-4b7e-9f55-0d5a3e0f9a11","customerId":"customer-1",
                 "amount":12.50,"placedAt":"2027-01-01T10:00:00Z"}"""));

        verify(store).save(new Order(UUID.fromString("6f1c1d5e-7f0b-4b7e-9f55-0d5a3e0f9a11"),
                "customer-1", new BigDecimal("12.50"), Instant.parse("2027-01-01T10:00:00Z")));
    }

    @Test
    void rethrowsAMalformedOrderSoTheOffsetIsNotCommitted() {
        assertThatThrownBy(() -> listener.onOrder(record("{\"orderId\": \"broken\", \"amount\": ")))
                .isInstanceOf(InvalidOrderException.class)
                .hasMessageStartingWith("Cannot parse order payload");

        verify(store, never()).save(any());
        assertThat(MDC.get("offset")).isNull();
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("orders", 1, 4812L, "customer-1", value);
    }
}
