package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

/** One record of a Kafka topic, unchanged. */
public record TopicRecord(String topic, int partition, long offset, Instant time, String key, String value) {
}
