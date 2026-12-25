package dev.incidentagent.agent.queue;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.followup.FollowUps;
import dev.incidentagent.agent.followup.Paging;
import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Briefing;
import dev.incidentagent.agent.investigation.DiagnosisStatus;
import dev.incidentagent.agent.investigation.Investigator;
import dev.incidentagent.agent.investigation.Prompts;
import dev.incidentagent.agent.investigation.ProposedAction;
import dev.incidentagent.agent.investigation.Recorder;
import dev.incidentagent.agent.investigation.Strategy;
import dev.incidentagent.agent.learning.Lessons;
import dev.incidentagent.agent.llm.LocalModel;
import dev.incidentagent.agent.llm.Prices;
import dev.incidentagent.agent.llm.Tokens;
import dev.incidentagent.agent.source.SourceReport;
import dev.incidentagent.agent.source.SourceWatch;
import dev.incidentagent.agent.store.FollowUpState;
import dev.incidentagent.agent.store.InvestigationOptions;
import dev.incidentagent.agent.store.InvestigationStore;
import dev.incidentagent.agent.store.Job;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Takes investigations from the queue and runs them. The queue is a database table, so a restart loses nothing and
 * several copies of this service can share the work. A copy owns a run as long as it renews its lease.
 */
@Service
public class InvestigationService {

    private static final Logger log = LoggerFactory.getLogger(InvestigationService.class);

    private final Investigator investigator;
    private final InvestigationStore store;
    private final OutsidePermission permission;
    private final Lessons lessons;
    private final ToolBox gateway;
    private final Paging paging;
    private final FollowUps followUps;
    private final SourceWatch sources;
    private final LocalModel model;
    private final AgentProperties properties;
    private final JsonMapper json;
    private final MeterRegistry metrics;
    /** Null if the model's price isn't known. */
    private final Prices prices;
    private final String version;
    private final String self = "agent-" + UUID.randomUUID();
    private final ExecutorService workers;
    /** One thread per task, so a slow gateway can't delay the lease. */
    private final ScheduledExecutorService timer = Executors.newScheduledThreadPool(5);
    private volatile boolean stopping;

    public InvestigationService(Investigator investigator, InvestigationStore store, OutsidePermission permission,
            Lessons lessons, ToolBox gateway, Paging paging, FollowUps followUps, SourceWatch sources, LocalModel model, AgentProperties properties, JsonMapper json, MeterRegistry metrics) {
        this.investigator = investigator;
        this.store = store;
        this.permission = permission;
        this.lessons = lessons;
        this.gateway = gateway;
        this.paging = paging;
        this.followUps = followUps;
        this.sources = sources;
        this.model = model;
        this.properties = properties;
        this.json = json;
        this.metrics = metrics;
        this.prices = Prices.of(properties);
        this.version = Prompts.version(properties);
        this.workers = Executors.newFixedThreadPool(properties.queue().workers());
        Gauge.builder("investigation.waiting", store, InvestigationStore::waiting).register(metrics);
    }

    @EventListener(ApplicationReadyEvent.class)
    void begin() {
        var queue = properties.queue();
        for (int i = 0; i < queue.workers(); i++) workers.submit(this::work);
        repeat("lease renewal", queue.lease().dividedBy(4), () -> {
            store.renew(self, queue.lease());
            int recovered = store.recover(queue.maxAttempts());
            if (recovered > 0) log.warn("{} investigations lost their worker and were queued again or ended", recovered);
        });
        repeat("permission check", properties.permission().poll(), this::checkPermissions);
        repeat("follow-up", properties.followUp().poll(), followUps::check);
        repeat("source check", properties.sourceChecks().every(), sources::check);
        repeat("cleanup", Duration.ofHours(1), () -> {
            if (!properties.retention().isZero()) store.deleteOlderThan(properties.retention());
        });
    }

    private void repeat(String name, Duration every, Runnable task) {
        timer.scheduleWithFixedDelay(() -> {
            try {
                task.run();
            } catch (RuntimeException e) { // An exception would cancel every later run.
                log.error("The {} failed and will be tried again", name, e);
            }
        }, 0, every.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Puts an investigation in the queue. Empty if this alert is being investigated or was a moment ago. */
    public Optional<UUID> start(Alert alert, String alertKey, Strategy strategy, InvestigationOptions options) {
        int waiting = store.waiting();
        if (waiting >= properties.queue().maxWaiting()) throw new QueueFullException(waiting);
        var id = UUID.randomUUID();
        boolean added = store.enqueue(id, alert, alertKey, strategy, properties.model().name(), version, options,
                properties.repeatAfter());
        return added ? Optional.of(id) : Optional.empty();
    }

    private void work() {
        while (!stopping) {
            try {
                var job = store.claim(self, properties.queue().lease());
                if (job.isPresent()) handle(job.get());
                else Thread.sleep(properties.queue().poll().toMillis());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.error("The queue can't be read. Trying again in 5 seconds", e);
                try {
                    Thread.sleep(5_000);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    private void handle(Job job) {
        try (var id = MDC.putCloseable("investigation", job.id().toString())) {
            if (overBudget()) {
                store.decline(job.id(), "The daily budget of $" + properties.dailyBudgetUsd().toPlainString() + " is used up");
                count(job, "DECLINED");
                return;
            }
            // Asked again for every attempt: after a restart the service may use another model.
            if (properties.model().outside()) {
                var decision = permission.check(job.id());
                if (decision.answer() == PermissionAnswer.NOT_YET) {
                    store.awaitPermission(job.id(), self);
                    return;
                }
                if (decision.answer() == PermissionAnswer.NO) {
                    store.decline(job.id(), decision.reason());
                    count(job, "DECLINED");
                    return;
                }
            }
            String problem = model.problem();
            if (problem != null) {
                log.warn("Investigation not started: {}", problem);
                store.fail(job.id(), self, problem);
                count(job, "FAILED");
                return;
            }
            run(job);
        }
    }

    private boolean overBudget() {
        BigDecimal limit = properties.dailyBudgetUsd();
        return limit.signum() > 0 && store.spentSince(Duration.ofDays(1)).compareTo(limit) >= 0;
    }

    /** No thread waits for a person. Each waiting investigation is looked at again and again until there is an answer. */
    private void checkPermissions() {
        for (var waiting : store.waitingForPermission()) {
            var decision = permission.check(waiting.id());
            switch (decision.answer()) {
                case YES -> store.permitted(waiting.id());
                case NO -> store.decline(waiting.id(), decision.reason());
                case NOT_YET -> {
                    if (waiting.createdAt().plus(properties.permission().maxWait()).isBefore(Instant.now())) {
                        store.decline(waiting.id(), "Nobody gave permission in time");
                    }
                }
            }
        }
    }

    private void run(Job job) {
        var id = job.id();
        long start = System.nanoTime();
        var recorder = new Recorder() {
            @Override
            public void step(String kind, String name, String evidence, String request, String response, long latency) {
                store.addStep(id, kind, name, evidence, request, response, latency);
                if (kind.equals("MODEL_CALL") || kind.equals("TOOL_CALL")) {
                    metrics.timer("investigation.step", "kind", kind, "name", name).record(latency, TimeUnit.MILLISECONDS);
                }
            }

            @Override
            public void sources(SourceReport report) {
                if (job.options().proposeActions()) sources.tellNow(report); // An evaluation tells nobody.
            }

            @Override
            public void degraded(Collection<String> down) {
                store.degraded(id, down);
            }

            @Override
            public void used(Tokens tokens) {
                BigDecimal cost = prices == null ? null : prices.cost(tokens);
                store.addUsage(id, tokens, cost);
                metrics.counter("investigation.tokens", "type", "input").increment(tokens.input());
                metrics.counter("investigation.tokens", "type", "cached").increment(tokens.cacheRead());
                metrics.counter("investigation.tokens", "type", "output").increment(tokens.output());
                if (cost != null) metrics.counter("investigation.cost.usd").increment(cost.doubleValue());
            }
        };
        String status;
        try {
            if (job.attempt() > 1) {
                recorder.step("RESTARTED", "attempt " + job.attempt(), null, "", "The service stopped during the last attempt", 0);
            }
            var outcome = investigator.investigate(id.toString(), job.alert(), job.strategy(), job.options().useKnowledge(),
                    briefing(job), recorder);
            status = outcome.diagnosis().status().name();
            var diagnosis = outcome.diagnosis();
            if (!diagnosis.notChecked().isEmpty()) metrics.counter("investigation.degraded").increment();
            var page = paging.decide(diagnosis);
            FollowUpState followUp = null;
            if (job.options().proposeActions()) {
                if (diagnosis.proposedAction() != null && diagnosis.status() == DiagnosisStatus.DIAGNOSED
                        && propose(id, diagnosis.proposedAction(), recorder)) followUp = FollowUpState.WAITING_FOR_APPROVAL;
                if (page.team() != null) paging.send(job.incident(), job.alert(), diagnosis, page, recorder);
            } else if (page.team() != null) {
                recorder.step("PAGE", page.team(), null, page.reason(), "Not sent: this is an evaluation", 0);
            }
            if (!store.finish(id, self, outcome, followUp)) {
                log.warn("Another copy took over this investigation, so this result is dropped");
                return;
            }
            log.info("Investigation finished: {} {}", status, outcome.diagnosis().faultType());
        } catch (Exception e) {
            if (stopping) return; // stop() puts it back in the queue.
            log.error("Investigation failed", e);
            status = "FAILED";
            store.fail(id, self, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        count(job, status);
        metrics.timer("investigation.duration", "strategy", job.strategy().name(), "status", status)
                .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }

    private Briefing briefing(Job job) {
        boolean learn = job.options().useLessons();
        return new Briefing(job.options().useRunbook() ? properties.runbookFor(job.alert()) : null,
                learn ? lessons.recall(job.alert()) : "", learn ? lessons.known(job.alert()) : List.of(),
                store.failedRounds(job.incident()));
    }

    private void count(Job job, String status) {
        metrics.counter("investigation.finished", "strategy", job.strategy().name(), "status", status).increment();
    }

    /**
     * Sends the action to the gateway, which holds it until a person approves. A failure here keeps the diagnosis.
     * Returns true if the gateway holds it.
     */
    private boolean propose(UUID id, ProposedAction action, Recorder recorder) {
        long start = System.nanoTime();
        String answer;
        try {
            answer = gateway.call(action.tool(), action.arguments(), Map.of("investigationId", id.toString())).text();
        } catch (ToolCallException e) {
            answer = "ERROR: " + e.getMessage();
        }
        recorder.step("ACTION", action.tool(), null, json.writeValueAsString(action.arguments()), answer,
                (System.nanoTime() - start) / 1_000_000);
        return answer.startsWith("PENDING_APPROVAL") || answer.startsWith("ALREADY_");
    }

    /** Lets running investigations finish for a while, then hands the rest to the next copy. */
    @PreDestroy
    void stop() throws InterruptedException {
        stopping = true;
        workers.shutdown();
        if (!workers.awaitTermination(properties.queue().shutdownWait().toMillis(), TimeUnit.MILLISECONDS)) {
            workers.shutdownNow();
            workers.awaitTermination(2, TimeUnit.SECONDS);
        }
        timer.shutdownNow();
        int released = store.release(self);
        if (released > 0) log.info("{} unfinished investigations went back to the queue", released);
    }
}
