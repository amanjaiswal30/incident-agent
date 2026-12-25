package dev.incidentagent.agent.store;

import java.time.Instant;
import java.util.UUID;

/** An investigation that waits for permission to use an outside model. */
public record WaitingInvestigation(UUID id, Instant createdAt) {
}
