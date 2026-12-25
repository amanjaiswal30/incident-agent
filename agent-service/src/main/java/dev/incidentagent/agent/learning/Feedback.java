package dev.incidentagent.agent.learning;

/**
 * @param faultType the real cause, or NO_FAULT
 * @param component where it was; not needed for NO_FAULT
 * @param note      how to recognise it next time
 */
public record Feedback(String faultType, String component, String note, String person) {
}
