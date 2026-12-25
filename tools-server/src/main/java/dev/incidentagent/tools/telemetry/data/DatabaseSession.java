package dev.incidentagent.tools.telemetry.data;

/** A connection to Postgres, and what it waits for. */
public record DatabaseSession(int pid, String application, String user, String state, String waitingOn, long seconds,
        String blockedBy, String query) {
}
