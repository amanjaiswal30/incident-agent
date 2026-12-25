package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

public record TopicRecord(String topic, int partition, long offset, Instant time, String key, String value) {
}
