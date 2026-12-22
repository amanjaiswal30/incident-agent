package dev.incidentagent.demo.api;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import org.springframework.stereotype.Component;

@Component
class PaymentClient {

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final ApiProperties properties;
    private final MeterRegistry metrics;

    PaymentClient(ApiProperties properties, MeterRegistry metrics) {
        this.properties = properties;
        this.metrics = metrics;
    }

    void authorize() {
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

    static class PaymentException extends RuntimeException {
        PaymentException(String message) {
            super(message);
        }
    }
}
