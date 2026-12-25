package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.llm.Tokens;

public record InvestigationResult(Diagnosis diagnosis, String problem, Tokens tokens, int toolCalls) {
}
