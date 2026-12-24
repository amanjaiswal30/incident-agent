package dev.incidentagent.tools;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Where the tools get their data. The live system and a recorded case implement the same interface, and
 * all filtering and formatting happens above it, so the agent can't tell which one it is using.
 */
interface Telemetry {

    /** The moment "now" means for this source. */
    Instant now();

    List<LogLine> logs(Instant since);

    ConsumerGroup consumerGroup();

    List<Series> metric(ToolsProperties.Metric metric, Instant since);

    Optional<TopicRecord> record(String topic, int partition, long offset);

    List<Change> changes();

    Database database();

    /** Empty if this source can't tell. */
    Optional<Boolean> firing(String alert);

    record LogLine(Instant time, String service, String level, String message, Integer partition, Long offset) {
    }

    record ConsumerGroup(String groupId, String state, List<PartitionState> partitions) {
    }

    record PartitionState(String topic, int partition, Long committedOffset, long endOffset, String consumer) {
        long lag() {
            return committedOffset == null ? endOffset : endOffset - committedOffset;
        }
    }

    record Series(Map<String, String> labels, List<Point> points) {
    }

    record Point(Instant time, double value) {
    }

    record TopicRecord(String topic, int partition, long offset, Instant time, String key, String value) {
    }

    record Change(String id, Instant time, String service, String setting, String oldValue, String newValue,
            String summary) {
    }

    record Database(List<Session> sessions, List<TableUse> tables, List<String> indexes) {
    }

    record Session(int pid, String application, String user, String state, String waitingOn, long seconds,
            String blockedBy, String query) {
    }

    record TableUse(String table, long sequentialScans, long rowsReadBySequentialScans, long indexScans,
            long liveRows) {
    }

    /** Everything one recorded case needs. */
    record Snapshot(Instant capturedAt, List<LogLine> logs, ConsumerGroup consumerGroup,
            Map<String, List<Series>> metrics, List<TopicRecord> records, List<Change> changes, Database database) {
    }
}
