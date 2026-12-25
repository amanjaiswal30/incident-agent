package dev.incidentagent.agent.source;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.config.SourceCheckSettings;
import dev.incidentagent.agent.followup.Paging;
import dev.incidentagent.agent.llm.LocalModel;
import dev.incidentagent.mcp.SourceNames;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.Unavailable;
import dev.incidentagent.team.Teams;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Tells the on-call team when a source stops answering, and when it answers again. It runs all the time and needs no
 * alert, because without Prometheus there are no alerts.
 */
@Component
public class SourceWatch {

    private static final Logger log = LoggerFactory.getLogger(SourceWatch.class);

    private final SourceStore store;
    private final ToolBox gateway;
    private final Paging paging;
    private final SourceCheckSettings settings;
    private final LocalModel model;
    private final MeterRegistry metrics;
    private final Map<String, Boolean> answers = new ConcurrentHashMap<>();

    public SourceWatch(SourceStore store, ToolBox gateway, Paging paging, LocalModel model, AgentProperties properties, MeterRegistry metrics) {
        this.store = store;
        this.gateway = gateway;
        this.paging = paging;
        this.model = model;
        this.settings = properties.sourceChecks();
        this.metrics = metrics;
    }

    public void check() {
        if (model.used()) {
            String problem = model.problem();
            show(LocalModel.NAME, problem == null);
            if (problem == null) up(LocalModel.NAME);
            else store.down(LocalModel.NAME, problem);
        } else {
            store.forget(LocalModel.NAME); // The setting may have changed while it was down.
        }
        update(SourceReport.ask(gateway), settings.notifyAfter());
    }

    /** An investigation is about to run without a source, so there is no time to wait whether it comes back. */
    public void tellNow(SourceReport report) {
        try {
            update(report, Duration.ZERO);
        } catch (RuntimeException e) {
            log.warn("The state of the sources could not be saved", e); // The investigation matters more.
        }
    }

    private void update(SourceReport report, Duration notifyAfter) {
        if (!report.known()) return;
        String noServer = report.down().get(Unavailable.TOOLS_SERVER);
        show(Unavailable.TOOLS_SERVER, noServer == null);
        if (noServer != null) {
            // Nothing is known about the sources behind it, and pages go through it, so they have to wait.
            store.down(Unavailable.TOOLS_SERVER, noServer);
            return;
        }
        up(Unavailable.TOOLS_SERVER);
        for (String source : SourceNames.ALL) {
            String reason = report.down().get(source);
            show(source, reason == null);
            if (reason == null) up(source);
            else store.down(source, reason);
        }
        store.due(notifyAfter, Unavailable.TOOLS_SERVER).stream().collect(Collectors.groupingBy(OutageNotice::noticeId)).forEach((id, sources) -> {
            String names = sources.stream().map(OutageNotice::source).collect(Collectors.joining(", "));
            String text = sources.stream().map(due -> "%s has not answered since %s. %s".formatted(due.source(), clock(due.since()), due.reason()))
                    .collect(Collectors.joining("\n")) + (names.contains(LocalModel.NAME) ? "\n\nNothing can be investigated until the model works again."
                    : "\n\nInvestigations run without " + (sources.size() > 1 ? "them" : "it") + " and are marked as DEGRADED.")
                    + (names.contains(SourceNames.PROMETHEUS) ? "\nNo alert can fire while Prometheus is down, so new problems stay unnoticed." : "");
            if (tell(id, "Not working: " + names, text)) store.sent(id);
        });
    }

    private void up(String source) {
        store.up(source).ifPresent(outage -> {
            var lasted = Duration.between(outage.since(), Instant.now());
            log.info("{} answers again after {} seconds", source, lasted.toSeconds());
            // Nobody could be told while the tools server was down. A short restart is not worth a message.
            boolean missed = source.equals(Unavailable.TOOLS_SERVER) && lasted.compareTo(settings.notifyAfter()) >= 0;
            if (outage.noticeId() == null && !missed) return;
            var id = outage.noticeId() == null ? UUID.randomUUID()
                    : UUID.nameUUIDFromBytes((outage.noticeId() + source).getBytes(StandardCharsets.UTF_8));
            tell(id, "Works again: " + source, "%s answers again. It did not answer for %s, from %s.%s".formatted(source,
                    lasted.toMinutes() < 1 ? "less than a minute" : lasted.toMinutes() + " min", clock(outage.since()),
                    missed ? "\nNo investigation was possible in that time, and this message could not be sent earlier." : ""));
        });
    }

    /** Returns false if it should be tried again. */
    private boolean tell(UUID id, String title, String text) {
        var page = paging.onCall(text);
        if (page.team() == null) return true; // Paging is off. The web page and the metric still show it.
        try {
            var answer = gateway.call(Teams.TOOL, new TreeMap<>(Map.of("team", page.team(), "title", title, "message", text)),
                    Map.of("investigationId", id.toString()));
            if (!answer.isError()) return true;
            log.warn("The on-call team was not told \"{}\": {}", title, answer.text());
        } catch (ToolCallException e) {
            log.warn("The on-call team was not told \"{}\": {}", title, e.getMessage());
        }
        return false;
    }

    private static Instant clock(Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS);
    }

    private void show(String source, boolean up) {
        if (answers.put(source, up) == null) {
            Gauge.builder("source.up", answers, all -> all.get(source) ? 1 : 0).tag("source", source).register(metrics);
        }
    }
}
