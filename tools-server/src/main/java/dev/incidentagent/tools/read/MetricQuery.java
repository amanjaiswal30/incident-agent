package dev.incidentagent.tools.read;

import static dev.incidentagent.tools.read.ToolText.clock;
import static dev.incidentagent.tools.read.ToolText.number;
import static dev.incidentagent.tools.read.ToolText.unavailable;

import dev.incidentagent.tools.config.ToolsProperties;
import dev.incidentagent.tools.telemetry.MetricCatalog;
import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import dev.incidentagent.tools.telemetry.data.MetricPoint;
import dev.incidentagent.tools.telemetry.data.MetricSeries;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Reads one metric from Prometheus as a short list of values. {@link MetricTool} offers it to the model. */
@Component
class MetricQuery {

    private final TelemetrySwitch telemetry;
    private final MetricCatalog metrics;
    private final ToolsProperties limits;

    MetricQuery(TelemetrySwitch telemetry, MetricCatalog metrics, ToolsProperties limits) {
        this.telemetry = telemetry;
        this.metrics = metrics;
        this.limits = limits;
    }

    String query(String name, Integer minutes) {
        var metric = metrics.find(name == null ? "" : name.trim());
        if (metric == null) return "Unknown metric '" + name + "'. Available:\n" + metrics.describe();
        var source = telemetry.current();
        int window = ToolText.clampMinutes(minutes, limits);
        List<MetricSeries> series;
        try {
            series = source.metric(metric, source.now().minus(Duration.ofMinutes(window)));
        } catch (RuntimeException e) {
            return unavailable("Prometheus", e);
        }
        if (series.isEmpty()) return "No data for %s in the last %d minutes.".formatted(metric.name(), window);
        return metric.name() + " (" + metric.description() + ")\n" + series.stream()
                .sorted((a, b) -> label(a).compareTo(label(b)))
                .map(this::describe).collect(Collectors.joining("\n")) + "\n";
    }

    /** Evenly spaced values, always including the latest. */
    private String describe(MetricSeries series) {
        List<MetricPoint> points = series.points();
        var values = new ArrayList<String>();
        int count = Math.min(limits.maxMetricPoints(), points.size());
        for (int i = 0; i < count; i++) {
            var point = points.get(count == 1 ? 0 : i * (points.size() - 1) / (count - 1));
            values.add(clock(point.time()) + "=" + number(point.value()));
        }
        double min = points.stream().mapToDouble(MetricPoint::value).min().orElse(0);
        double max = points.stream().mapToDouble(MetricPoint::value).max().orElse(0);
        String label = label(series);
        return "%slatest=%s min=%s max=%s | %s".formatted(label.isEmpty() ? "" : label + ": ",
                number(points.get(points.size() - 1).value()), number(min), number(max), String.join(" ", values));
    }

    private static String label(MetricSeries series) {
        var labels = new TreeMap<>(series.labels());
        if (labels.containsKey("kind") || labels.size() > 1) labels.remove("job");
        return labels.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(" "));
    }
}
