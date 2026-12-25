package dev.incidentagent.tools.telemetry.data;

import java.time.Instant;

public record Change(String id, Instant time, String service, String setting, String oldValue, String newValue,
        String summary) {
}
