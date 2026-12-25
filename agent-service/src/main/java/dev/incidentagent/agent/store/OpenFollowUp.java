package dev.incidentagent.agent.store;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Diagnosis;
import dev.incidentagent.agent.investigation.ProposedAction;
import java.time.Instant;
import java.util.UUID;

/** An investigation whose action is being decided or checked. Its incident is the ID of the first round. */
public record OpenFollowUp(UUID id, UUID incident, int round, Alert alert, Diagnosis diagnosis, FollowUpState state, Instant since, Instant clearSince) {
    public ProposedAction action() {
        return diagnosis.proposedAction();
    }
}
