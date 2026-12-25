package dev.incidentagent.agent.web;

import dev.incidentagent.agent.investigation.Alert;
import java.util.List;

record AlertWebhook(List<Alert> alerts) {
}
