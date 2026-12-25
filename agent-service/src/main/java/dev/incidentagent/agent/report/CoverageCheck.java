package dev.incidentagent.agent.report;

/**
 * @param reason   the runbook question that led to this check, or what the model said; empty if it said nothing
 * @param answered false if the source didn't respond
 * @param result   the beginning of the answer
 */
public record CoverageCheck(String evidenceId, String source, String tool, String arguments, String reason, boolean answered,
        String result, int latencyMs) {
}
