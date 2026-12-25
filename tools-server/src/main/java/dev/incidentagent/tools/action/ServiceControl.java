package dev.incidentagent.tools.action;

import dev.incidentagent.tools.config.ToolsProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Calls the services' management endpoints. */
@Component
public class ServiceControl {

    private final ToolsProperties properties;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public ServiceControl(ToolsProperties properties) {
        this.properties = properties;
    }

    Set<String> services() {
        return properties.managementUrls().keySet();
    }

    public String restart(String service) {
        try {
            post(service, "restart", "{}");
            return service + " is restarting";
        } catch (IOException e) {
            return service + " is not running; it will use the current settings when it next starts";
        }
    }

    String skipRecord(int partition, long offset) {
        try {
            return post(properties.skipService(), "skiprecord", "{\"partition\":%d,\"offset\":%d}".formatted(partition, offset));
        } catch (IOException e) {
            throw new IllegalStateException(properties.skipService() + " is not running", e);
        }
    }

    private String post(String service, String endpoint, String body) throws IOException {
        String base = properties.managementUrls().get(service);
        if (base == null) throw new IllegalArgumentException("Unknown service " + service + ". Known: " + services());
        var request = HttpRequest.newBuilder(URI.create(base + "/actuator/" + endpoint))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            var response = http.send(request, BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                throw new IllegalStateException("HTTP " + response.statusCode() + ": " + response.body());
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
