package dev.incidentagent.agent.web;

import java.util.List;
import java.util.UUID;

record StartedInvestigations(List<UUID> investigations) {
}
