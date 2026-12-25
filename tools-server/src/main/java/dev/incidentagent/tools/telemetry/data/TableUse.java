package dev.incidentagent.tools.telemetry.data;

public record TableUse(String table, long sequentialScans, long rowsReadBySequentialScans, long indexScans,
        long liveRows) {
}
