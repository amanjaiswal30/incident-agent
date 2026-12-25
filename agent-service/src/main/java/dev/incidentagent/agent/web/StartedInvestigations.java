package dev.incidentagent.agent.web;

import java.util.List;
import java.util.UUID;

/** The IDs of new investigations. Empty if the alert is being investigated already. */
record StartedInvestigations(List<UUID> investigations) {
}
