package dev.incidentagent.demo.api.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.incidentagent.demo.api.config.ApiProperties;
import dev.incidentagent.demo.api.payment.PaymentClient;
import dev.incidentagent.demo.api.payment.PaymentException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

class OrderControllerTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final PaymentClient payments = mock(PaymentClient.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final OrderRequest request = new OrderRequest("customer-7", new BigDecimal("12.50"));

    @Test
    void publishesTheOrderKeyedByCustomer() {
        assertThat(publishedBy(controller(1)).get("amount").isNumber()).isTrue();
    }

    @Test
    void eventVersionTwoPublishesTheAmountAsAnObject() {
        assertThat(publishedBy(controller(2)).at("/amount/currency").stringValue()).isEqualTo("EUR");
    }

    @Test
    void publishesNothingWhenPaymentFails() {
        doThrow(new PaymentException("declined")).when(payments).authorize();

        assertThatThrownBy(() -> controller(1).place(request)).isInstanceOf(PaymentException.class);
        verifyNoInteractions(kafka);
    }

    private OrderController controller(int eventVersion) {
        var properties = new ApiProperties(eventVersion, URI.create("http://unused"), Duration.ofSeconds(1), 1);
        return new OrderController(kafka, json, payments, properties);
    }

    private tools.jackson.databind.JsonNode publishedBy(OrderController controller) {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        assertThat(controller.place(request).join().getStatusCode().value()).isEqualTo(202);
        var payload = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq("orders"), eq("customer-7"), payload.capture());
        return json.readTree(payload.getValue());
    }
}
