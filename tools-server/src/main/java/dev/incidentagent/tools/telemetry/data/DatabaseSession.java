package dev.incidentagent.tools.telemetry.data;

public record DatabaseSession(int pid, String application, String user, String state, String waitingOn, long seconds,
        String blockedBy, String query) {
}
