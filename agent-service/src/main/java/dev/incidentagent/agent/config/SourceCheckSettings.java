package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;

/** @param notifyAfter how long a source is down before the on-call team is told */
public record SourceCheckSettings(@NotNull Duration every, @NotNull Duration notifyAfter) {
}
