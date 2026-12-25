package dev.incidentagent.agent.investigation;

/** @param fixedBy the action after which the alert cleared; null if there was none */
public record KnownCause(String actual, String note, int times, ProposedAction fixedBy) {

    public String faultType() {
        return actual.split(" ", 2)[0];
    }
}
