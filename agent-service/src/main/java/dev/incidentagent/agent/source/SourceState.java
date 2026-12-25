package dev.incidentagent.agent.source;

import java.time.Instant;

/** @param downSince null while the source answers */
public record SourceState(String source, Instant downSince, String reason, Instant checkedAt) {
}
