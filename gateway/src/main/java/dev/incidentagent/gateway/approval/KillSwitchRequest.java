package dev.incidentagent.gateway.approval;

/**
 * Stops all actions, or allows them again.
 *
 * @param person who did it
 */
record KillSwitchRequest(boolean on, String person) {
}
