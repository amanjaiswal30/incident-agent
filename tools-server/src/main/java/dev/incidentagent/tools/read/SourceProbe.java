package dev.incidentagent.tools.read;

/** Throws if the source doesn't answer. */
interface SourceProbe {
    void run() throws Exception;
}
