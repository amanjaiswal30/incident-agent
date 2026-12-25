package dev.incidentagent.tools.read;

import static dev.incidentagent.tools.read.ToolText.clock;
import static dev.incidentagent.tools.read.ToolText.isSet;
import static dev.incidentagent.tools.read.ToolText.shorten;
import static dev.incidentagent.tools.read.ToolText.unavailable;

import dev.incidentagent.tools.config.ToolsProperties;
import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import dev.incidentagent.tools.telemetry.data.LogLine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Searches the log files of the services. */
@Component
class LogTools {

    /** Order IDs and numbers. Without them, lines about different orders look the same and can be counted. */
    private static final Pattern VARIABLE = Pattern.compile("[0-9a-f]{8}-[0-9a-f-]{27}|\\d+");

    private final TelemetrySwitch telemetry;
    private final ToolsProperties limits;

    LogTools(TelemetrySwitch telemetry, ToolsProperties limits) {
        this.telemetry = telemetry;
        this.limits = limits;
    }

    @McpTool(name = "search_logs", annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false,
            openWorldHint = false),
            description = """
                    Search service logs, newest first. Lines that differ only in numbers or IDs are shown once with \
                    a count; use contains to see one of them. All filters are optional.""")
    String searchLogs(
            @McpToolParam(required = false, description = "Only this service") String service,
            @McpToolParam(required = false, description = "Only this level: ERROR, WARN or INFO") String level,
            @McpToolParam(required = false, description = "Only lines containing this text, ignoring case") String contains,
            @McpToolParam(required = false, description = "How many minutes to look back") Integer minutes) {
        var source = telemetry.current();
        int window = ToolText.clampMinutes(minutes, limits);
        // Lines that differ only in numbers and IDs count as one kind. The partition stays separate, and the number of
        // offsets is shown, because one bad record and many bad records are different faults.
        record Group(String service, String level, String pattern, Integer partition) {
        }
        var groups = new LinkedHashMap<Group, List<LogLine>>();
        List<LogLine> lines;
        try {
            lines = source.logs(source.now().minus(Duration.ofMinutes(window)));
        } catch (RuntimeException e) {
            return unavailable("The log source", e);
        }
        if (lines.isEmpty()) {
            return "The log source has no lines at all for the last %d minutes, from any service. This does not show that there were no errors."
                    .formatted(window);
        }
        for (int i = lines.size() - 1; i >= 0; i--) {
            LogLine line = lines.get(i);
            if (isSet(service) && !line.service().equalsIgnoreCase(service.trim())) continue;
            if (isSet(level) && !line.level().equalsIgnoreCase(level.trim())) continue;
            if (isSet(contains) && !line.message().toLowerCase(Locale.ROOT)
                    .contains(contains.trim().toLowerCase(Locale.ROOT))) continue;
            groups.computeIfAbsent(new Group(line.service(), line.level(),
                    VARIABLE.matcher(line.message()).replaceAll("#"), line.partition()), key -> new ArrayList<>()).add(line);
        }
        if (groups.isEmpty()) {
            return "No matching log lines in the last %d minutes (%d lines before filtering).".formatted(window, lines.size());
        }
        var out = new StringBuilder("%d kinds of line in the last %d minutes%s:\n".formatted(groups.size(), window,
                groups.size() > limits.logs().maxKinds() ? ", newest " + limits.logs().maxKinds() + " shown" : ""));
        groups.values().stream().limit(limits.logs().maxKinds()).forEach(group -> {
            LogLine newest = group.get(0);
            out.append("%s %s %s".formatted(clock(newest.time()), newest.level(), newest.service()));
            if (newest.partition() != null) {
                out.append(" partition=%d offset=%d".formatted(newest.partition(), newest.offset()));
            }
            out.append(" ").append(shorten(newest.message(), limits.logs().maxLineLength()));
            if (group.size() > 1) {
                boolean same = group.stream().map(LogLine::message).distinct().count() == 1;
                long offsets = group.stream().map(LogLine::offset).filter(Objects::nonNull).distinct().count();
                out.append(" [%s %d times since %s%s]".formatted(same ? "repeated" : "with other numbers or IDs,",
                        group.size(), clock(group.get(group.size() - 1).time()),
                        offsets > 1 ? ", at " + offsets + " different offsets" : ""));
            }
            out.append("\n");
        });
        return out.toString();
    }
}
