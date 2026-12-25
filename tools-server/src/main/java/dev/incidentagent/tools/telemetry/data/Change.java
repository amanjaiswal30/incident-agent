package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

/**
 * A deploy or a configuration change.
 *
 * @param setting null if it was only a note
 */
public record Change(String id, Instant time, String service, String setting, String oldValue, String newValue,
        String summary) {
}
