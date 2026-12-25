package dev.incidentagent.tools.telemetry.data;

import java.util.List;

public record ConsumerGroup(String groupId, String state, List<PartitionState> partitions) {
}
