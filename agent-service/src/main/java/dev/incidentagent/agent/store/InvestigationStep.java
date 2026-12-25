package dev.incidentagent.agent.store;

import java.time.Instant;

/**
 * One thing that happened during an investigation, in order.
 *
 * @param kind for example MODEL_CALL, TOOL_CALL, RUNBOOK or THOUGHT
 * @param evidenceId set for tool results
 */
public record InvestigationStep(int seq, String kind, String name, String evidenceId, String request, String response, int latencyMs,
        Instant createdAt) {
}
