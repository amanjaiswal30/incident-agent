package dev.incidentagent.agent.web;

import dev.incidentagent.agent.config.AgentProperties;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What the web page must know before a person has entered a token. Nothing here is secret. */
@RestController
public class UiSettings {

    public static final String PATH = "/ui-settings";

    private final AgentProperties properties;

    public UiSettings(AgentProperties properties) {
        this.properties = properties;
    }

    @GetMapping(PATH)
    Map<String, Object> settings() {
        String token = properties.apiToken();
        return Map.of("gatewayUrl", properties.publicGatewayUrl(), "needsToken", token != null && !token.isBlank());
    }
}
