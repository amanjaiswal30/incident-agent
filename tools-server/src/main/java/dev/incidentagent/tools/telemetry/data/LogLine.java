package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

/**
 * One line of a log.
 *
 * @param partition the Kafka partition it is about, or null
 * @param offset the record it is about, or null
 */
public record LogLine(Instant time, String service, String level, String message, Integer partition, Long offset) {
}
