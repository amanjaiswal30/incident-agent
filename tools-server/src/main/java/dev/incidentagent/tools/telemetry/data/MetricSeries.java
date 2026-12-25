package dev.incidentagent.tools.telemetry.data;

import java.util.List;
import java.util.Map;

public record MetricSeries(Map<String, String> labels, List<MetricPoint> points) {
}
