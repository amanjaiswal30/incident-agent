package dev.incidentagent.agent;

/** Receives every step of a run as it happens. */
interface Recorder {

    void step(String kind, String name, String evidenceId, String request, String response, long latencyMs);

    /** Called after every model call, so a run that crashes later still shows what it cost. */
    default void used(Tokens tokens) {
    }
}
