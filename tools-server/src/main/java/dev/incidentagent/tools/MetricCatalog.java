package dev.incidentagent.tools;

import dev.incidentagent.tools.ToolsProperties.Metric;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** The metrics from tools-server/config/tools.yml. The agent picks a name, so it can't send an arbitrary or malformed query. */
@Component
class MetricCatalog {

    static final String COMMITTED_OFFSET = "committed_offset";

    private final Map<String, Metric> metrics = new LinkedHashMap<>();

    MetricCatalog(ToolsProperties properties) {
        for (Metric metric : properties.metrics()) {
            if (metrics.put(metric.name(), metric) != null) {
                throw new IllegalArgumentException("tools.metrics has two metrics named " + metric.name());
            }
        }
    }

    /** Null if there is no metric with this name. */
    Metric find(String name) {
        return metrics.get(name);
    }

    List<Metric> all() {
        return List.copyOf(metrics.values());
    }

    List<String> names() {
        return List.copyOf(metrics.keySet());
    }

    String describe() {
        return metrics.values().stream().map(m -> m.name() + ": " + m.description()).collect(Collectors.joining("\n"));
    }
}
