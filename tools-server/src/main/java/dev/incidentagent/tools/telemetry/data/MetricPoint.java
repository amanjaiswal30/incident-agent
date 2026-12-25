package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

/** One value at one time. */
public record MetricPoint(Instant time, double value) {
}
