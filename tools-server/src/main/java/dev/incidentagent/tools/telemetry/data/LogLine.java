package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

public record LogLine(Instant time, String service, String level, String message, Integer partition, Long offset) {
}
