package dev.incidentagent.tools.telemetry.data;

import java.util.List;

/** The state of the consumer group and its partitions. */
public record ConsumerGroup(String groupId, String state, List<PartitionState> partitions) {
}
