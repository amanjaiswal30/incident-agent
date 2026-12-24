package dev.incidentagent.agent;

import java.util.Collection;

/** Receives every step of a run as it happens. */
interface Recorder {

    void step(String kind, String name, String evidenceId, String request, String response, long latencyMs);

    /** Called before anything else, and before a model costs money. */
    default void sources(SourceReport report) {
    }

    /** Called when a source stops answering during the run, with every source that is down so far. */
    default void degraded(Collection<String> down) {
    }

    /** Called after every model call, so a run that crashes later still shows what it cost. */
    default void used(Tokens tokens) {
    }
}
