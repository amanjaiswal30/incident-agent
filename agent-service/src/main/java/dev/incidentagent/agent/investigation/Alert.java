package dev.incidentagent.agent.investigation;

import java.util.Map;
import java.util.TreeMap;

/** One alert in Alertmanager's webhook format. Unknown fields are ignored. */
public record Alert(String status, Map<String, String> labels, Map<String, String> annotations, String startsAt,
        String fingerprint) {

    /** Tells whether an alert is firing. For the agent itself, after an action; it isn't offered to the model. */
    public static final String CHECK_TOOL = "check_alert";

    public Alert {
        labels = labels == null ? Map.of() : labels;
        annotations = annotations == null ? Map.of() : annotations;
    }

    public String name() {
        return labels.getOrDefault("alertname", "unknown");
    }

    public String key() {
        return fingerprint == null || fingerprint.isBlank() ? new TreeMap<>(labels).toString() : fingerprint;
    }

    String describe() {
        return "labels: %s\nannotations: %s\nstarted: %s".formatted(new TreeMap<>(labels), new TreeMap<>(annotations),
                startsAt == null ? "unknown" : startsAt);
    }
}
