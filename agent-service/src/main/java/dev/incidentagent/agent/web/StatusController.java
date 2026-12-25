package dev.incidentagent.agent.web;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.report.Analytics;
import dev.incidentagent.agent.source.SourceState;
import dev.incidentagent.agent.source.SourceStore;
import dev.incidentagent.team.Teams;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Facts about this service: its model, the teams, the sources, and what it has cost. */
@RestController
@RequestMapping("/api")
class StatusController {

    private final AgentProperties properties;
    private final Teams teams;
    private final SourceStore sources;
    private final Analytics analytics;

    StatusController(AgentProperties properties, Teams teams, SourceStore sources, Analytics analytics) {
        this.properties = properties;
        this.teams = teams;
        this.sources = sources;
        this.analytics = analytics;
    }

    /** Lets the evaluation runner ask before it sends recorded data to a model elsewhere. */
    @GetMapping("/model")
    Map<String, Object> model() {
        return Map.of("name", properties.model().name(), "host", properties.model().host(), "outside", properties.model().outside());
    }

    /** Who owns which component. The evaluation compares it with the team that would have been paged. */
    @GetMapping("/teams")
    Map<String, Object> teams() {
        var owners = new TreeMap<String, String>();
        teams.teams().forEach(team -> team.owns().forEach(component -> owners.put(component, team.name())));
        return Map.of("onCall", teams.onCall(), "owners", owners);
    }

    /** Which sources answer, and since when the others don't. */
    @GetMapping("/sources")
    List<SourceState> sources() {
        return sources.all();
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
}
