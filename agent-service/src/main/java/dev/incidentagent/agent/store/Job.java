package dev.incidentagent.agent.store;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Strategy;
import java.util.UUID;

/** @param attempt 1 for the first try */
public record Job(UUID id, Alert alert, Strategy strategy, InvestigationOptions options, int attempt,
        UUID incident, int round) {
}
