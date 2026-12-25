package dev.incidentagent.agent.source;

import java.time.Instant;
import java.util.UUID;

/** @param noticeId null if nobody was told */
record Outage(Instant since, UUID noticeId) {
}
