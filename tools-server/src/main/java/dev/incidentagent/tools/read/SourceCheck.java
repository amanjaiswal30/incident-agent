package dev.incidentagent.tools.read;

import dev.incidentagent.mcp.SourceNames;
import dev.incidentagent.tools.config.ToolsProperties;
import dev.incidentagent.tools.knowledge.KnowledgeBase;
import dev.incidentagent.tools.telemetry.LiveTelemetry;
import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Asks every source whether it answers. Only the agent's code uses this; it isn't offered to the model. */
@Component
class SourceCheck {

    private final TelemetrySwitch telemetry;
    private final Map<String, SourceProbe> probes;
    private final Duration timeout;
    /** A probe that hangs is not started a second time, so a dead source can't use up all threads. */
    private final Map<String, CompletableFuture<Void>> running = new ConcurrentHashMap<>();
    private final ExecutorService threads = Executors.newCachedThreadPool(task -> {
        var thread = new Thread(task, "source-check");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    SourceCheck(TelemetrySwitch telemetry, KnowledgeBase knowledge, ToolsProperties properties) {
        this(telemetry, probes(telemetry.live(), knowledge), properties.checkTimeout());
    }

    SourceCheck(TelemetrySwitch telemetry, Map<String, SourceProbe> probes, Duration timeout) {
        this.telemetry = telemetry;
        this.probes = probes;
        this.timeout = timeout;
    }

    private static Map<String, SourceProbe> probes(LiveTelemetry live, KnowledgeBase knowledge) {
        var probes = new LinkedHashMap<String, SourceProbe>();
        probes.put(SourceNames.LOGS, live::checkLogs);
        probes.put(SourceNames.KAFKA, live::consumerGroup);
        probes.put(SourceNames.PROMETHEUS, live::checkPrometheus);
        probes.put(SourceNames.CHANGES, live::changes);
        probes.put(SourceNames.POSTGRES, live::checkDatabase);
        probes.put(SourceNames.ARTICLES, knowledge::check);
        return probes;
    }

    @McpTool(name = "check_sources", annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false,
            openWorldHint = false), description = "Show which sources answer now.")
    String checkSources() {
        // A recorded case needs none of the live sources.
        if (!telemetry.isLive()) return "recorded case: every source is in the recording";
        probes.forEach((name, probe) -> running.compute(name, (key, last) -> last == null || last.isDone()
                ? CompletableFuture.runAsync(() -> run(probe), threads) : last));
        long deadline = System.nanoTime() + timeout.toNanos();
        return probes.keySet().stream().map(name -> name + ": " + result(running.get(name), deadline)).collect(Collectors.joining("\n"));
    }

    private static void run(SourceProbe probe) {
        try {
            probe.run();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private String result(CompletableFuture<Void> probe, long deadline) {
        try {
            probe.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            return "ok";
        } catch (TimeoutException e) {
            return "down, no answer within " + timeout.toSeconds() + " seconds";
        } catch (ExecutionException e) {
            String reason = String.valueOf(e.getCause().getMessage()).replaceAll("\\s+", " ");
            return "down, " + (reason.length() > 200 ? reason.substring(0, 200) + "..." : reason);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
