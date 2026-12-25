package dev.incidentagent.agent.source;

import java.time.Instant;
import java.util.UUID;

/**
 * A source the on-call team should hear about.
 *
 * @param noticeId the same for all sources that are reported together
 */
record OutageNotice(String source, String reason, Instant since, UUID noticeId) {
}
