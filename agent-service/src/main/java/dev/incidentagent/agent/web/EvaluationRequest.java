package dev.incidentagent.agent.web;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Strategy;

/** One test run. Compared with an alert, the caller also chooses the strategy and what the agent may use. */
record EvaluationRequest(Alert alert, Strategy strategy, boolean useKnowledge, boolean useLessons,
        Boolean useRunbook) {
}
