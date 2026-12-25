package dev.incidentagent.agent.store;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Diagnosis;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of the table <code>investigation</code>, as the web page gets it.
 *
 * @param incident ID of the first round, the same for all rounds of one incident
 * @param followUp a {@link FollowUpState}, or null if no action was proposed
 * @param degraded sources that didn't answer, or null
 * @param evaluation true if it was a test run
 */
public record Investigation(UUID id, Alert alert, String strategy, String status, Diagnosis diagnosis, String failure,
        String model, String promptVersion, int inputTokens, int cacheReadTokens,
        int cacheWriteTokens, int outputTokens, BigDecimal costUsd, int toolCalls, Instant startedAt, Instant finishedAt,
        UUID incident, int round, String followUp, String degraded, boolean evaluation) {
}
