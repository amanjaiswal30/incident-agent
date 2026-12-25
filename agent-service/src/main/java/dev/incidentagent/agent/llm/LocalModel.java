package dev.incidentagent.agent.llm;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.config.ModelSettings;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Whether the Ollama on this machine is ready. It is started by hand, so it is often simply not running. */
@Component
public class LocalModel {

    public static final String NAME = "The model";

    private final ModelSettings model;
    private final String url;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public LocalModel(AgentProperties properties, @Value("${spring.ai.openai.base-url:}") String url, JsonMapper json) {
        this.model = properties.model();
        this.url = url;
        this.json = json;
    }

    /** False for a hosted model, or one with an address of its own. Nothing is asked there. */
    public boolean used() {
        return model.local();
    }

    /** What to do, in words. Null if the model is ready. */
    public String problem() {
        if (!used()) return null;
        try {
            var request = HttpRequest.newBuilder(URI.create(url + "/models")).timeout(Duration.ofSeconds(5)).build();
            var answer = http.send(request, BodyHandlers.ofString());
            if (answer.statusCode() != 200) return "Ollama answered HTTP " + answer.statusCode() + " at " + url;
            for (JsonNode installed : json.readTree(answer.body()).path("data")) {
                if (model.name().equals(installed.path("id").asString(""))) return null;
            }
            return "Ollama runs, but " + model.name() + " is missing. Run: python3 infra/ollama.py";
        } catch (IOException | JacksonException e) {
            return "Ollama doesn't answer at " + url + ". Start it on your machine, then run: python3 infra/ollama.py";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
