package dev.incidentagent.demo.api.payment;

import dev.incidentagent.demo.api.config.ApiProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import org.springframework.stereotype.Component;

/**
 * Calls the payment provider, which is simulated by another container. One of the faults makes it slow or broken.
 */
@Component
public class PaymentClient {

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final ApiProperties properties;
    private final MeterRegistry metrics;

    public PaymentClient(ApiProperties properties, MeterRegistry metrics) {
        this.properties = properties;
        this.metrics = metrics;
    }

    public void authorize() {
        String failure = "not called";
        for (int attempt = 1; attempt <= properties.paymentAttempts(); attempt++) {
            failure = call();
            if (failure == null) return;
        }
        throw new PaymentException("Payment authorization failed after %d attempts: %s"
                .formatted(properties.paymentAttempts(), failure));
    }

    /** Returns null on success, otherwise the reason. */
    private String call() {
        var timer = Timer.start(metrics);
        String failure;
        try {
            var request = HttpRequest.newBuilder(properties.paymentsUrl())
                    .timeout(properties.paymentTimeout())
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            int status = http.send(request, BodyHandlers.discarding()).statusCode();
            failure = status == 200 ? null : "payments returned HTTP " + status;
        } catch (HttpTimeoutException e) {
            failure = "payments did not answer within " + properties.paymentTimeout().toMillis() + " ms";
        } catch (IOException e) {
            failure = "payments is unreachable: " + e.getClass().getSimpleName();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "interrupted";
        }
        timer.stop(metrics.timer("payment.calls", "outcome", failure == null ? "success" : "error"));
        return failure;
    }

}
