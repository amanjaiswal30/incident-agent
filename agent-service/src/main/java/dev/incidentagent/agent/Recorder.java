package dev.incidentagent.agent;

/** Receives every step of a run as it happens. */
interface Recorder {

    void step(String kind, String name, String evidenceId, String request, String response, long latencyMs);
}
