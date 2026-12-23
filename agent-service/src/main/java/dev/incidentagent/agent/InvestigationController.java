package dev.incidentagent.agent;

import dev.incidentagent.agent.InvestigationStore.Investigation;
import dev.incidentagent.agent.InvestigationStore.Step;
import java.util.List;
import java.util.Map;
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

    record EvaluationRequest(Alert alert, Strategy strategy, boolean useKnowledge, boolean useLessons) {
    }

    private final InvestigationService service;
    private final InvestigationStore store;
    private final Lessons lessons;
    private final AgentProperties properties;

    InvestigationController(InvestigationService service, InvestigationStore store, Lessons lessons,
            AgentProperties properties) {
        this.service = service;
        this.store = store;
        this.lessons = lessons;
        this.properties = properties;
    }

    /** Alertmanager webhook. An alert that is already being investigated is ignored. */
    @PostMapping("/alerts")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Started alerts(@RequestBody Webhook webhook) {
        return new Started(webhook.alerts().stream()
                .filter(alert -> !"resolved".equals(alert.status()))
                .flatMap(alert -> service.start(alert, alert.key(), Strategy.AGENT, true, true, true).stream())
                .toList());
    }

    /** For evaluation: choose the strategy, allow repeats, and never propose an action. */
    @PostMapping("/evaluations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Started evaluate(@RequestBody EvaluationRequest request) {
        return new Started(service.start(request.alert(), "evaluation-" + UUID.randomUUID(), request.strategy(),
                request.useKnowledge(), request.useLessons(), false).stream().toList());
    }

    @GetMapping("/investigations")
    List<Investigation> latest() {
        return store.latest();
    }

    @GetMapping("/investigations/{id}")
    Investigation find(@PathVariable UUID id) {
        return store.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** A person says what the real cause was. If the agent was wrong, later investigations are told. */
    @PostMapping("/investigations/{id}/feedback")
    Lessons.Saved feedback(@PathVariable UUID id, @RequestBody Lessons.Feedback feedback) {
        var run = find(id);
        if (run.diagnosis() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This investigation has no conclusion to correct");
        }
        try {
            return lessons.save(run, feedback);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** Lets the evaluation runner ask before it sends recorded data to a model elsewhere. */
    @GetMapping("/model")
    Map<String, Object> model() {
        return Map.of("name", properties.modelName(), "host", properties.modelHost(), "outside", properties.modelOutside());
    }

    /** The answers a person can choose from. */
    @GetMapping("/answers")
    Map<String, List<String>> answers() {
        var faultTypes = new java.util.ArrayList<String>(List.of(Lessons.NO_FAULT));
        for (FaultType type : FaultType.values()) faultTypes.add(type.name());
        return Map.of("faultTypes", faultTypes, "components", Diagnosis.COMPONENTS);
    }

    @GetMapping("/investigations/{id}/steps")
    List<Step> steps(@PathVariable UUID id) {
        return store.steps(id);
    }
}
