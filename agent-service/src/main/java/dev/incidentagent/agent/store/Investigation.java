package dev.incidentagent.agent.store;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Diagnosis;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record Investigation(UUID id, Alert alert, String strategy, String status, Diagnosis diagnosis, String failure,
        String model, String promptVersion, int inputTokens, int cacheReadTokens,
        int cacheWriteTokens, int outputTokens, BigDecimal costUsd, int toolCalls, Instant startedAt, Instant finishedAt,
        UUID incident, int round, String followUp, String degraded, boolean evaluation) {
}
