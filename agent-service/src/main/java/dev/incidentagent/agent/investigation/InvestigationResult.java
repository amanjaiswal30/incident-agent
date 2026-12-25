package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.llm.Tokens;

/**
 * What the loop returns.
 *
 * @param problem why there is no conclusion; null if there is one
 */
public record InvestigationResult(Diagnosis diagnosis, String problem, Tokens tokens, int toolCalls) {
}
