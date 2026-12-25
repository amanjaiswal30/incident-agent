package dev.incidentagent.agent.web;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.learning.Feedback;
import dev.incidentagent.agent.learning.Lessons;
import dev.incidentagent.agent.learning.SavedFeedback;
import dev.incidentagent.agent.report.Coverage;
import dev.incidentagent.agent.store.Investigation;
import dev.incidentagent.agent.store.InvestigationStep;
import dev.incidentagent.agent.store.InvestigationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** What the web page shows about investigations, and the correction a person can send. */
@RestController
@RequestMapping("/api")
class InvestigationController {

    private final InvestigationStore store;
    private final Lessons lessons;
    private final AgentProperties properties;

    InvestigationController(InvestigationStore store, Lessons lessons, AgentProperties properties) {
        this.store = store;
        this.lessons = lessons;
        this.properties = properties;
    }

    @GetMapping("/investigations")
    List<Investigation> latest(@RequestParam(required = false) Boolean evaluations) {
        return store.latest(evaluations);
    }

    @GetMapping("/investigations/{id}")
    Investigation find(@PathVariable UUID id) {
        return store.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/investigations/{id}/steps")
    List<InvestigationStep> steps(@PathVariable UUID id) {
        return store.steps(id);
    }

    /** What was looked at, and what couldn't be. */
    @GetMapping("/investigations/{id}/checks")
    Coverage checks(@PathVariable UUID id) {
        return Coverage.of(store.steps(id));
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

    /** The answers a person can choose from. */
    @GetMapping("/answers")
    Map<String, List<String>> answers() {
        var faultTypes = new ArrayList<String>(List.of(Lessons.NO_FAULT));
        faultTypes.addAll(properties.system().faultNames());
        return Map.of("faultTypes", faultTypes, "components", properties.system().components());
    }
}
