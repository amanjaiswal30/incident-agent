package dev.incidentagent.tools.telemetry.data;

import java.util.List;
import java.util.Map;

/** The values of one metric for one set of labels. */
public record MetricSeries(Map<String, String> labels, List<MetricPoint> points) {
}
