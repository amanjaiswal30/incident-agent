package dev.incidentagent.agent.web;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Strategy;

record EvaluationRequest(Alert alert, Strategy strategy, boolean useKnowledge, boolean useLessons,
        Boolean useRunbook) {
}
