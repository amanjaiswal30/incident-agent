package dev.incidentagent.agent.queue;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.followup.Paging;
import dev.incidentagent.agent.investigation.Briefing;
import dev.incidentagent.agent.investigation.Diagnosis;
import dev.incidentagent.agent.investigation.DiagnosisStatus;
import dev.incidentagent.agent.investigation.Investigator;
import dev.incidentagent.agent.investigation.ProposedAction;
import dev.incidentagent.agent.investigation.Recorder;
import dev.incidentagent.agent.learning.Lessons;
import dev.incidentagent.agent.llm.LocalModel;
import dev.incidentagent.agent.llm.Prices;
import dev.incidentagent.agent.source.SourceWatch;
import dev.incidentagent.agent.store.FollowUpState;
import dev.incidentagent.agent.store.FollowUpStore;
import dev.incidentagent.agent.store.InvestigationStore;
import dev.incidentagent.agent.store.Job;
import dev.incidentagent.agent.store.JobQueue;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Handles one investigation from the queue: may it run, run it, then deal with the result. The investigation itself is
 * done by {@link Investigator}.
 */
@Component
class JobRunner {

    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);

    private final Investigator investigator;
    private final JobQueue queue;
    private final InvestigationStore store;
    private final FollowUpStore followUps;
    private final OutsidePermission permission;
    private final Lessons lessons;
    private final ToolBox gateway;
    private final Paging paging;
    private final SourceWatch sources;
    private final LocalModel model;
    private final AgentProperties properties;
    private final JsonMapper json;
    private final MeterRegistry metrics;
    /** Null if the model's price isn't known. */
    private final Prices prices;
    private volatile boolean stopping;

    JobRunner(Investigator investigator, JobQueue queue, InvestigationStore store, FollowUpStore followUps,
            OutsidePermission permission, Lessons lessons, ToolBox gateway, Paging paging, SourceWatch sources,
            LocalModel model, AgentProperties properties, JsonMapper json, MeterRegistry metrics) {
        this.investigator = investigator;
        this.queue = queue;
        this.store = store;
        this.followUps = followUps;
        this.permission = permission;
        this.lessons = lessons;
        this.gateway = gateway;
        this.paging = paging;
        this.sources = sources;
        this.model = model;
        this.properties = properties;
        this.json = json;
        this.metrics = metrics;
        this.prices = Prices.of(properties);
    }

    /** From now on a run that breaks off is not a failure. It goes back to the queue. */
    void stopping() {
        stopping = true;
    }

    /** @param worker the name under which the job was taken from the queue */
    void handle(Job job, String worker) {
        try (var id = MDC.putCloseable("investigation", job.id().toString())) {
            if (mayRun(job, worker)) run(job, worker);
        }
    }

    /** Checks the budget, the permission and the model, in this order. Records the reason if the answer is no. */
    private boolean mayRun(Job job, String worker) {
        if (overBudget()) {
            decline(job, "The daily budget of $" + properties.dailyBudgetUsd().toPlainString() + " is used up");
            return false;
        }
        // Asked again for every attempt: after a restart the service may use another model.
        if (properties.model().outside()) {
            var decision = permission.check(job.id());
            if (decision.answer() == PermissionAnswer.NOT_YET) {
                queue.awaitPermission(job.id(), worker);
                return false;
            }
            if (decision.answer() == PermissionAnswer.NO) {
                decline(job, decision.reason());
                return false;
            }
        }
        String problem = model.problem();
        if (problem != null) {
            log.warn("Investigation not started: {}", problem);
            queue.fail(job.id(), worker, problem);
            count(job, "FAILED");
            return false;
        }
        return true;
    }

    private boolean overBudget() {
        BigDecimal limit = properties.dailyBudgetUsd();
        return limit.signum() > 0 && store.spentSince(Duration.ofDays(1)).compareTo(limit) >= 0;
    }

    private void decline(Job job, String reason) {
        queue.decline(job.id(), reason);
        count(job, "DECLINED");
    }

    private void run(Job job, String worker) {
        long start = System.nanoTime();
        var recorder = new JobRecorder(job, store, sources, metrics, prices);
        String status;
        try {
            if (job.attempt() > 1) {
                recorder.step("RESTARTED", "attempt " + job.attempt(), null, "", "The service stopped during the last attempt", 0);
            }
            var settings = properties.hiding(job.options().hiddenCause(), job.options().unlisted());
            var result = investigator.investigate(job.id().toString(), job.alert(), job.strategy(), job.options().useKnowledge(),
                    briefing(job, settings), recorder, settings);
            var diagnosis = result.diagnosis();
            status = diagnosis.status().name();
            if (!diagnosis.notChecked().isEmpty()) metrics.counter("investigation.degraded").increment();
            var followUp = act(job, diagnosis, recorder);
            if (!queue.finish(job.id(), worker, result, followUp)) {
                log.warn("Another copy took over this investigation, so this result is dropped");
                return;
            }
            log.info("Investigation finished: {} {}", status, diagnosis.faultType());
        } catch (Exception e) {
            if (stopping) return; // QueueWorkers puts it back in the queue.
            log.error("Investigation failed", e);
            status = "FAILED";
            queue.fail(job.id(), worker, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        count(job, status);
        metrics.timer("investigation.duration", "strategy", job.strategy().name(), "status", status)
                .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }

    /** What earlier incidents taught, as far as this job may use it. */
    private Briefing briefing(Job job, AgentProperties settings) {
        boolean learn = job.options().useLessons();
        return new Briefing(job.options().useRunbook() ? settings.runbookFor(job.alert().name()) : null,
                learn ? lessons.recall(job.alert()) : "", learn ? lessons.known(job.alert()) : List.of(),
                followUps.failedRounds(job.incident()));
    }

    /**
     * Proposes the action and pages the team that should know. An evaluation does neither.
     *
     * @return WAITING_FOR_APPROVAL if a person has to decide about an action, otherwise null
     */
    private FollowUpState act(Job job, Diagnosis diagnosis, Recorder recorder) {
        var page = paging.decide(diagnosis);
        if (!job.options().proposeActions()) {
            if (page.team() != null) recorder.step("PAGE", page.team(), null, page.reason(), "Not sent: this is an evaluation", 0);
            return null;
        }
        boolean waiting = diagnosis.proposedAction() != null && diagnosis.status() == DiagnosisStatus.DIAGNOSED
                && propose(job.id(), diagnosis.proposedAction(), recorder);
        if (page.team() != null) paging.send(job.incident(), job.alert(), diagnosis, page, recorder);
        return waiting ? FollowUpState.WAITING_FOR_APPROVAL : null;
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

    private void count(Job job, String status) {
        metrics.counter("investigation.finished", "strategy", job.strategy().name(), "status", status).increment();
    }
}
