package dev.incidentagent.agent.queue;

import dev.incidentagent.agent.investigation.Recorder;
import dev.incidentagent.agent.llm.Prices;
import dev.incidentagent.agent.llm.Tokens;
import dev.incidentagent.agent.source.SourceReport;
import dev.incidentagent.agent.source.SourceWatch;
import dev.incidentagent.agent.store.InvestigationStore;
import dev.incidentagent.agent.store.Job;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.concurrent.TimeUnit;

/**
 * Saves every step of one investigation the moment it happens, so the web page can show it live, and counts it in the
 * metrics.
 */
class JobRecorder implements Recorder {

    private final Job job;
    private final InvestigationStore store;
    private final SourceWatch sources;
    private final MeterRegistry metrics;
    /** Null if the model's price isn't known. */
    private final Prices prices;

    JobRecorder(Job job, InvestigationStore store, SourceWatch sources, MeterRegistry metrics, Prices prices) {
        this.job = job;
        this.store = store;
        this.sources = sources;
        this.metrics = metrics;
        this.prices = prices;
    }

    @Override
    public void step(String kind, String name, String evidenceId, String request, String response, long latencyMs) {
        store.addStep(job.id(), kind, name, evidenceId, request, response, latencyMs);
        if (kind.equals("MODEL_CALL") || kind.equals("TOOL_CALL")) {
            metrics.timer("investigation.step", "kind", kind, "name", name).record(latencyMs, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public void sources(SourceReport report) {
        if (job.options().proposeActions()) sources.tellNow(report); // An evaluation tells nobody.
    }

    @Override
    public void degraded(Collection<String> down) {
        store.degraded(job.id(), down);
    }

    @Override
    public void used(Tokens tokens) {
        BigDecimal cost = prices == null ? null : prices.cost(tokens);
        store.addUsage(job.id(), tokens, cost);
        metrics.counter("investigation.tokens", "type", "input").increment(tokens.input());
        metrics.counter("investigation.tokens", "type", "cached").increment(tokens.cacheRead());
        metrics.counter("investigation.tokens", "type", "output").increment(tokens.output());
        if (cost != null) metrics.counter("investigation.cost.usd").increment(cost.doubleValue());
    }
}
