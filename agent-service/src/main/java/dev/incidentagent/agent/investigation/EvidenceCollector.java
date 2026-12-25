package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.Limits;
import dev.incidentagent.agent.source.Source;
import dev.incidentagent.agent.source.SourceReport;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.Unavailable;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls the read tools for one investigation and files every result under an evidence ID: E1, E2 and so on. It also
 * remembers which sources didn't answer, so they aren't asked again.
 */
class EvidenceCollector {

    private final ToolBox gateway;
    private final Limits limits;
    private final JsonMapper json;
    private final Clock clock;
    private final Instant deadline;
    private final Recorder recorder;
    /** Sent with every call, so the gateway can tell which investigation it belongs to. */
    private final Map<String, Object> meta;
    private final Map<String, ToolOutput> results = new LinkedHashMap<>();
    /** Sources that didn't answer, in the order they were noticed. */
    private final Set<String> down = new LinkedHashSet<>();
    private boolean everythingDown;
    private int calls;

    EvidenceCollector(String investigationId, ToolBox gateway, Limits limits, JsonMapper json, Clock clock, Instant deadline,
            Recorder recorder) {
        this.gateway = gateway;
        this.limits = limits;
        this.json = json;
        this.clock = clock;
        this.deadline = deadline;
        this.recorder = recorder;
        this.meta = Map.of("investigationId", investigationId);
    }

    /** Asks every source whether it answers, so that it is clear from the first second what can't be seen. */
    void checkSources() {
        long start = System.nanoTime();
        var report = SourceReport.ask(gateway);
        everythingDown = report.nothingAnswers();
        down.addAll(everythingDown ? Source.ALL : report.down().keySet());
        recorder.step("SOURCE_CHECK", down.isEmpty() ? "before the start" : "DEGRADED", null, SourceReport.TOOL,
                report.describe(), millisSince(start));
        recorder.sources(report);
        recorder.degraded(down);
    }

    /** Runs a read tool and returns its result as text for the model, with the new evidence ID in front. */
    String collect(String tool, Map<String, Object> args) {
        String source = Source.of(tool);
        if (everythingDown || down.contains(source)) {
            down.add(source);
            return "%s was not asked again, because %s did not answer before."
                    .formatted(tool, everythingDown ? "the tools server" : source);
        }
        calls++;
        String evidenceId = nextId();
        long start = System.nanoTime();
        String text = ask(tool, args);
        // Reading twice does no harm, and many failures last only a moment.
        for (int i = 0; i < limits.toolRetries() && Unavailable.is(text) && clock.instant().isBefore(deadline); i++) {
            text = ask(tool, args);
        }
        if (Unavailable.is(text)) {
            down.add(source);
            everythingDown |= Unavailable.isEverything(text);
            recorder.degraded(down);
        }
        if (text.length() > limits.maxResultLength()) {
            text = text.substring(0, limits.maxResultLength())
                    + "\n[cut: %d more characters]".formatted(text.length() - limits.maxResultLength());
        }
        // Only what the model was shown counts as evidence.
        results.put(evidenceId, new ToolOutput(tool, text));
        String arguments = json.writeValueAsString(args);
        recorder.step("TOOL_CALL", tool, evidenceId, arguments, text, millisSince(start));
        return "[%s] %s %s\n%s".formatted(evidenceId, tool, arguments, text);
    }

    private String ask(String tool, Map<String, Object> args) {
        try {
            var result = gateway.call(tool, args, meta);
            return (result.isError() && !Unavailable.is(result.text()) ? "ERROR: " : "") + result.text();
        } catch (ToolCallException e) {
            return Unavailable.answer(Unavailable.TOOLS_SERVER, "Neither did the gateway. " + e.getMessage());
        }
    }

    /** The ID that the next result will get. */
    String nextId() {
        return "E" + (results.size() + 1);
    }

    /** Everything collected so far, by evidence ID. */
    Map<String, ToolOutput> results() {
        return Collections.unmodifiableMap(results);
    }

    int calls() {
        return calls;
    }

    boolean noCallsLeft() {
        return calls >= limits.maxToolCalls();
    }

    Set<String> down() {
        return Collections.unmodifiableSet(down);
    }

    /** True if no tool can answer at all. */
    boolean nothingAnswers() {
        return everythingDown;
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
