package dev.incidentagent.tools.admin;

import dev.incidentagent.tools.action.ServiceControl;
import dev.incidentagent.tools.change.ChangeLog;
import dev.incidentagent.tools.telemetry.MetricCatalog;
import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import dev.incidentagent.tools.telemetry.data.Change;
import dev.incidentagent.tools.telemetry.data.LogLine;
import dev.incidentagent.tools.telemetry.data.MetricSeries;
import dev.incidentagent.tools.telemetry.data.Snapshot;
import dev.incidentagent.tools.telemetry.data.TopicRecord;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** For the fault scripts and the evaluation runner. Off in production. */
@ConditionalOnProperty(name = "tools.admin-enabled", havingValue = "true")
@RestController
@RequestMapping("/admin")
class AdminController {

    private static final int LOG_LINES_PER_SERVICE = 400;

    private final TelemetrySwitch telemetry;
    private final ChangeLog changeLog;
    private final ServiceControl control;
    private final MetricCatalog catalog;

    AdminController(TelemetrySwitch telemetry, ChangeLog changeLog, ServiceControl control, MetricCatalog catalog) {
        this.telemetry = telemetry;
        this.changeLog = changeLog;
        this.control = control;
        this.catalog = catalog;
    }

    /** With a setting: apply it and restart the service. Without one: only record that something happened. */
    @PostMapping("/changes")
    Change change(@RequestBody ChangeRequest request) {
        if (request.setting() == null) return changeLog.note(request.service(), request.summary());
        var change = changeLog.set(request.service(), request.setting(), request.value(), request.summary());
        control.restart(request.service());
        return change;
    }

    @DeleteMapping("/changes")
    void clearChanges() {
        var changed = changeLog.all().stream().filter(c -> c.setting() != null).map(Change::service)
                .collect(Collectors.toSet());
        changeLog.clear();
        changed.forEach(control::restart);
    }

    /** Records everything the read tools could return for the time since a fault began. */
    @GetMapping("/snapshot")
    Snapshot capture(@RequestParam Instant since) {
        var live = telemetry.live();
        var logs = new ArrayList<LogLine>();
        live.logs(since).stream().collect(Collectors.groupingBy(LogLine::service)).values().forEach(lines ->
                logs.addAll(lines.subList(Math.max(0, lines.size() - LOG_LINES_PER_SERVICE), lines.size())));
        logs.sort(java.util.Comparator.comparing(LogLine::time));
        var metrics = new LinkedHashMap<String, List<MetricSeries>>();
        catalog.all().forEach(metric -> metrics.put(metric.name(), live.metric(metric, since)));
        var group = live.consumerGroup();
        var records = new ArrayList<TopicRecord>();
        for (var p : group.partitions()) {
            long committed = p.committedOffset() == null ? 0 : p.committedOffset();
            for (long offset = Math.max(0, committed - 2); offset < Math.min(p.endOffset(), committed + 5); offset++) {
                live.record(p.topic(), p.partition(), offset).ifPresent(records::add);
            }
        }
        return new Snapshot(live.now(), logs, group, metrics, records, live.changes(), live.database());
    }

    @PutMapping("/snapshot")
    void useSnapshot(@RequestBody Snapshot snapshot) {
        telemetry.use(snapshot);
    }

    @DeleteMapping("/snapshot")
    void useLive() {
        telemetry.useLive();
    }

    @GetMapping("/mode")
    Map<String, String> mode() {
        return Map.of("source", telemetry.isLive() ? "live" : "snapshot");
    }
}
