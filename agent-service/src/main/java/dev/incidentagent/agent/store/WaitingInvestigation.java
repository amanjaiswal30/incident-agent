package dev.incidentagent.agent.store;

import java.time.Instant;
import java.util.UUID;

public record WaitingInvestigation(UUID id, Instant createdAt) {
}
