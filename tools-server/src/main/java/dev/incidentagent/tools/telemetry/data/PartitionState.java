package dev.incidentagent.tools.telemetry.data;

public record PartitionState(String topic, int partition, Long committedOffset, long endOffset, String consumer) {
    public long lag() {
        return committedOffset == null ? endOffset : endOffset - committedOffset;
    }
}
