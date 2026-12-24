package dev.incidentagent.tools;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Answers from one recorded case. */
class SnapshotTelemetry implements Telemetry {

    private final Snapshot snapshot;

    SnapshotTelemetry(Snapshot snapshot) {
        this.snapshot = snapshot;
    }

    @Override
    public Instant now() {
        return snapshot.capturedAt();
    }

    @Override
    public List<LogLine> logs(Instant since) {
        return snapshot.logs().stream().filter(line -> !line.time().isBefore(since)).toList();
    }

    @Override
    public ConsumerGroup consumerGroup() {
        return snapshot.consumerGroup();
    }

    @Override
    public List<Series> metric(ToolsProperties.Metric metric, Instant since) {
        return snapshot.metrics().getOrDefault(metric.name(), List.of()).stream()
                .map(series -> new Series(series.labels(),
                        series.points().stream().filter(point -> !point.time().isBefore(since)).toList()))
                .filter(series -> !series.points().isEmpty())
                .toList();
    }

    @Override
    public Optional<TopicRecord> record(String topic, int partition, long offset) {
        return snapshot.records().stream()
                .filter(r -> r.topic().equals(topic) && r.partition() == partition && r.offset() == offset)
                .findFirst();
    }

    @Override
    public List<Change> changes() {
        return snapshot.changes();
    }

    @Override
    public Database database() {
        return snapshot.database();
    }

    @Override
    public Optional<Boolean> firing(String alert) {
        return Optional.empty();
    }
}
