package dev.incidentagent.agent.learning;

/** The answer to a person who sent a correction. */
public record SavedFeedback(boolean correct, String concluded, String actual) {
}
