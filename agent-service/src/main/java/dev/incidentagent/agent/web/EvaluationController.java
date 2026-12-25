package dev.incidentagent.agent.web;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.queue.InvestigationService;
import dev.incidentagent.agent.report.EvaluationReports;
import dev.incidentagent.agent.store.InvestigationOptions;
import dev.incidentagent.agent.store.InvestigationStore;
import dev.incidentagent.agent.store.Score;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** For evals/run.py and faults/faults.py, which know the right answers. Turned off with evaluations-enabled in agent.yml. */
@RestController
@RequestMapping("/api")
class EvaluationController {

    private final InvestigationService service;
    private final InvestigationStore store;
    private final AgentProperties properties;
    private final EvaluationReports reports;

    EvaluationController(InvestigationService service, InvestigationStore store, AgentProperties properties, EvaluationReports reports) {
        this.service = service;
        this.store = store;
        this.properties = properties;
        this.reports = reports;
    }

    /** For evaluation: choose the strategy, allow repeats, and never propose an action. */
    @PostMapping("/evaluations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    StartedInvestigations evaluate(@RequestBody EvaluationRequest request) {
        if (!properties.evaluationsEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Evaluations are turned off");
        if (request.alert() == null || request.strategy() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "alert and strategy are required");
        }
        if (request.hiddenCause() != null && !properties.system().faultNames().contains(request.hiddenCause())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "hiddenCause is not a fault type");
        }
        return new StartedInvestigations(service.start(request.alert(), "evaluation-" + UUID.randomUUID(), request.strategy(),
                new InvestigationOptions(request.useKnowledge(), request.useLessons(), false, request.useRunbook(),
                        request.hiddenCause(), request.unlisted())).stream().toList());
    }

    /** From evals/run.py and faults/faults.py, which know the right answer. */
    @PutMapping("/investigations/{id}/score")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void score(@PathVariable UUID id, @RequestBody Score score) {
        if (!properties.evaluationsEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Evaluations are turned off");
        if (!store.score(id, score)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @GetMapping("/evaluations")
    List<Map<String, Object>> reports() {
        return reports.latest();
    }

    @GetMapping("/evaluations/{id}")
    List<Map<String, Object>> report(@PathVariable String id) {
        return reports.runs(id);
    }
}
