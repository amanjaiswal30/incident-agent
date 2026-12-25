package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

public record MetricPoint(Instant time, double value) {
}
