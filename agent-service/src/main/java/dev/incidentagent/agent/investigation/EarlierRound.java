package dev.incidentagent.agent.investigation;

/** An earlier attempt at the same incident, whose fix didn't help. */
public record EarlierRound(int number, Diagnosis diagnosis) {
}
