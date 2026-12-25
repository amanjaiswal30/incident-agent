package dev.incidentagent.agent.queue;

/** @param reason why not, if the answer is NO */
record PermissionDecision(PermissionAnswer answer, String reason) {
}
