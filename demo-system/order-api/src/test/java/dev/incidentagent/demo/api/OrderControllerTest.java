package dev.incidentagent.demo.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

class OrderControllerTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final OrderController controller = new OrderController(kafka, json, "orders");

    @Test
    void publishesTheOrderKeyedByCustomer() {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));

        var response = controller.place(new OrderRequest("customer-7", new BigDecimal("12.50"))).join();

        var payload = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq("orders"), eq("customer-7"), payload.capture());
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(json.readValue(payload.getValue(), OrderPlaced.class)).isEqualTo(response.getBody());
    }

    @Test
    void doesNotAcceptTheOrderWhenKafkaRejectsIt() {
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        var response = controller.place(new OrderRequest("customer-7", BigDecimal.TEN));

        assertThat(response).isCompletedExceptionally();
    }
}
