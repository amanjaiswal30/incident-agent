package dev.incidentagent.tools.telemetry.data;

/** How a table is read. Many sequential scans of a big table point to a missing index. */
public record TableUse(String table, long sequentialScans, long rowsReadBySequentialScans, long indexScans,
        long liveRows) {
}
