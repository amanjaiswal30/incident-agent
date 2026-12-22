package dev.incidentagent.agent;

import dev.incidentagent.agent.InvestigationStore.Investigation;
import dev.incidentagent.agent.InvestigationStore.Step;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class InvestigationController {

    record Webhook(List<Alert> alerts) {
    }

    record Started(List<UUID> investigations) {
    }

    record EvaluationRequest(Alert alert, Strategy strategy, boolean useKnowledge) {
    }

    private final InvestigationService service;
    private final InvestigationStore store;

    InvestigationController(InvestigationService service, InvestigationStore store) {
        this.service = service;
        this.store = store;
    }

    /** Alertmanager webhook. An alert that is already being investigated is ignored. */
    @PostMapping("/alerts")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Started alerts(@RequestBody Webhook webhook) {
        return new Started(webhook.alerts().stream()
                .filter(alert -> !"resolved".equals(alert.status()))
                .flatMap(alert -> service.start(alert, alert.key(), Strategy.AGENT, true, true).stream())
                .toList());
    }

    /** For evaluation: choose the strategy, allow repeats, and never propose an action. */
    @PostMapping("/evaluations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Started evaluate(@RequestBody EvaluationRequest request) {
        return new Started(service.start(request.alert(), "evaluation-" + UUID.randomUUID(), request.strategy(),
                request.useKnowledge(), false).stream().toList());
    }

    @GetMapping("/investigations")
    List<Investigation> latest() {
        return store.latest();
    }

    @GetMapping("/investigations/{id}")
    Investigation find(@PathVariable UUID id) {
        return store.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/investigations/{id}/steps")
    List<Step> steps(@PathVariable UUID id) {
        return store.steps(id);
    }
}
