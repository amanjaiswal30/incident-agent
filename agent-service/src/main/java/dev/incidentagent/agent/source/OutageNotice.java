package dev.incidentagent.agent.source;

import java.time.Instant;
import java.util.UUID;

record OutageNotice(String source, String reason, Instant since, UUID noticeId) {
}
