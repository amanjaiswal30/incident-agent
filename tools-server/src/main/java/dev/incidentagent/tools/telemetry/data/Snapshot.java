package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Everything one recorded case needs. */
public record Snapshot(Instant capturedAt, List<LogLine> logs, ConsumerGroup consumerGroup,
        Map<String, List<MetricSeries>> metrics, List<TopicRecord> records, List<Change> changes, DatabaseState database) {
}
