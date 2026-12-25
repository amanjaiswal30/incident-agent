package dev.incidentagent.tools.telemetry.data;

/**
 * How far the consumer is in one partition.
 *
 * @param committedOffset null if nothing was read yet
 */
public record PartitionState(String topic, int partition, Long committedOffset, long endOffset, String consumer) {
    public long lag() {
        return committedOffset == null ? endOffset : endOffset - committedOffset;
    }
}
