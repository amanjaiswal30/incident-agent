package dev.incidentagent.agent.learning;

/**
 * A mistake that people corrected.
 *
 * @param concluded what the agent said
 * @param actual what it really was
 * @param times how often it happened
 */
record Lesson(String concluded, String actual, String note, int times) {
}
