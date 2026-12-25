package dev.incidentagent.agent.store;

import java.time.Instant;

public record InvestigationStep(int seq, String kind, String name, String evidenceId, String request, String response, int latencyMs,
        Instant createdAt) {
}
