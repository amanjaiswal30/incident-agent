package dev.incidentagent.gateway.approval;

/**
 * The body of an approval or a rejection.
 *
 * @param person who decided
 */
record DecisionRequest(String person) {
}
