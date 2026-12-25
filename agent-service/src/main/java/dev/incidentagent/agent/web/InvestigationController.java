package dev.incidentagent.agent.web;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.investigation.Strategy;
import dev.incidentagent.agent.learning.Feedback;
import dev.incidentagent.agent.learning.Lessons;
import dev.incidentagent.agent.learning.SavedFeedback;
import dev.incidentagent.agent.queue.InvestigationService;
import dev.incidentagent.agent.queue.QueueFullException;
import dev.incidentagent.agent.report.Analytics;
import dev.incidentagent.agent.report.Coverage;
import dev.incidentagent.agent.report.EvaluationReports;
import dev.incidentagent.agent.source.SourceState;
import dev.incidentagent.agent.source.SourceStore;
import dev.incidentagent.agent.store.Investigation;
import dev.incidentagent.agent.store.InvestigationOptions;
import dev.incidentagent.agent.store.InvestigationStep;
import dev.incidentagent.agent.store.InvestigationStore;
import dev.incidentagent.agent.store.Score;
import dev.incidentagent.team.Teams;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class InvestigationController {

    private final InvestigationService service;
    private final InvestigationStore store;
    private final Lessons lessons;
    private final AgentProperties properties;
    private final Teams teams;
    private final SourceStore sources;
    private final Analytics analytics;
    private final EvaluationReports reports;

    InvestigationController(InvestigationService service, InvestigationStore store, Lessons lessons,
            AgentProperties properties, Teams teams, SourceStore sources, Analytics analytics, EvaluationReports reports) {
        this.reports = reports;
        this.analytics = analytics;
        this.sources = sources;
        this.teams = teams;
        this.service = service;
        this.store = store;
        this.lessons = lessons;
        this.properties = properties;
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

    /** For evaluation: choose the strategy, allow repeats, and never propose an action. */
    @PostMapping("/evaluations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    StartedInvestigations evaluate(@RequestBody EvaluationRequest request) {
        if (!properties.evaluationsEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Evaluations are turned off");
        if (request.alert() == null || request.strategy() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "alert and strategy are required");
        }
        return new StartedInvestigations(service.start(request.alert(), "evaluation-" + UUID.randomUUID(), request.strategy(),
                new InvestigationOptions(request.useKnowledge(), request.useLessons(), false, request.useRunbook())).stream().toList());
    }

    /** Alertmanager sends the alert again after a 503, so nothing is lost. */
    @ExceptionHandler(QueueFullException.class)
    ResponseEntity<Map<String, String>> queueFull(QueueFullException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "60").body(Map.of("message", e.getMessage()));
    }

    @GetMapping("/investigations")
    List<Investigation> latest(@RequestParam(required = false) Boolean evaluations) {
        return store.latest(evaluations);
    }

    @GetMapping("/investigations/{id}")
    Investigation find(@PathVariable UUID id) {
        return store.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** A person says what the real cause was. If the agent was wrong, later investigations are told. */
    @PostMapping("/investigations/{id}/feedback")
    SavedFeedback feedback(@PathVariable UUID id, @RequestBody Feedback feedback) {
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
        return Map.of("name", properties.model().name(), "host", properties.model().host(), "outside", properties.model().outside());
    }

    /** Who owns which component. The evaluation compares it with the team that would have been paged. */
    @GetMapping("/teams")
    Map<String, Object> teams() {
        var owners = new java.util.TreeMap<String, String>();
        teams.teams().forEach(team -> team.owns().forEach(component -> owners.put(component, team.name())));
        return Map.of("onCall", teams.onCall(), "owners", owners);
    }

    /** Cost, time and accuracy. Live incidents and evaluations are never mixed. */
    @GetMapping("/analytics")
    Map<String, Object> analytics(@RequestParam(defaultValue = "7") int days, @RequestParam(defaultValue = "false") boolean evaluations,
            @RequestParam(defaultValue = "UTC") String zone) {
        if (days < 1 || days > Analytics.MAX_DAYS) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be 1 to " + Analytics.MAX_DAYS);
        try {
            return analytics.of(days, evaluations, ZoneId.of(zone));
        } catch (DateTimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown time zone");
        }
    }

    @GetMapping("/evaluations")
    List<Map<String, Object>> reports() {
        return reports.latest();
    }

    @GetMapping("/evaluations/{id}")
    List<Map<String, Object>> report(@PathVariable String id) {
        return reports.runs(id);
    }

    /** From evals/run.py and faults/faults.py, which know the right answer. */
    @PutMapping("/investigations/{id}/score")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void score(@PathVariable UUID id, @RequestBody Score score) {
        if (!properties.evaluationsEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Evaluations are turned off");
        if (!store.score(id, score)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    /** Which sources answer, and since when the others don't. */
    @GetMapping("/sources")
    List<SourceState> sources() {
        return sources.all();
    }

    /** The answers a person can choose from. */
    @GetMapping("/answers")
    Map<String, List<String>> answers() {
        var faultTypes = new java.util.ArrayList<String>(List.of(Lessons.NO_FAULT));
        faultTypes.addAll(properties.system().faultNames());
        return Map.of("faultTypes", faultTypes, "components", properties.system().components());
    }

    /** What was looked at, and what couldn't be. */
    @GetMapping("/investigations/{id}/checks")
    Coverage checks(@PathVariable UUID id) {
        return Coverage.of(store.steps(id));
    }

    @GetMapping("/investigations/{id}/steps")
    List<InvestigationStep> steps(@PathVariable UUID id) {
        return store.steps(id);
    }
}
