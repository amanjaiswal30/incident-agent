package dev.incidentagent.agent.web;

import dev.incidentagent.agent.investigation.Alert;
import java.util.List;

/** The body that Alertmanager sends. Its other fields aren't needed. */
record AlertWebhook(List<Alert> alerts) {
}
