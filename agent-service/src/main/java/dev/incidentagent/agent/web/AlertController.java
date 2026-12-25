package dev.incidentagent.agent.web;

import dev.incidentagent.agent.investigation.Strategy;
import dev.incidentagent.agent.queue.InvestigationService;
import dev.incidentagent.agent.store.InvestigationOptions;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The way in: Alertmanager posts every alert that fires to /api/alerts. Its address is in infra/alertmanager.yml. */
@RestController
@RequestMapping("/api")
class AlertController {

    private final InvestigationService service;

    AlertController(InvestigationService service) {
        this.service = service;
    }

    /** Alertmanager webhook. An alert that is already being investigated is ignored. */
    @PostMapping("/alerts")
    @ResponseStatus(HttpStatus.ACCEPTED)
    StartedInvestigations alerts(@RequestBody AlertWebhook webhook) {
        if (webhook.alerts() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "alerts is required");
        return new StartedInvestigations(webhook.alerts().stream()
                .filter(alert -> !"resolved".equals(alert.status()))
                .flatMap(alert -> service.start(alert, alert.key(), Strategy.AGENT, new InvestigationOptions(true, true, true, true)).stream())
                .toList());
    }
}
