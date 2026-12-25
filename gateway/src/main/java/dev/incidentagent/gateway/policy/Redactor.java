package dev.incidentagent.gateway.policy;

import dev.incidentagent.gateway.config.GatewayProperties;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Removes personal data and secrets from tool results, before the agent and any model see them. */
@Component
class Redactor {

    private final List<Pattern> patterns;

    /** A pattern that isn't valid stops the service at start. */
    Redactor(GatewayProperties properties) {
        this.patterns = properties.redact().stream().map(Pattern::compile).toList();
    }

    String clean(String text) {
        for (Pattern pattern : patterns) text = pattern.matcher(text).replaceAll("[redacted]");
        return text;
    }
}
