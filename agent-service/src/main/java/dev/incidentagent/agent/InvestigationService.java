package dev.incidentagent.agent;

import dev.incidentagent.agent.Diagnosis.Action;
import dev.incidentagent.agent.Diagnosis.Status;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
class InvestigationService {

    private static final Logger log = LoggerFactory.getLogger(InvestigationService.class);

    private final Investigator investigator;
    private final InvestigationStore store;
    private final OutsidePermission permission;
    private final Lessons lessons;
    private final ToolBox gateway;
    private final AgentProperties properties;
    private final JsonMapper json;
    /** Null if the model's price isn't known. */
    private final Prices prices;
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    /** Separate, so investigations that wait for a person don't block the ones that can run. */
    private final ExecutorService waiting = Executors.newCachedThreadPool();

    InvestigationService(Investigator investigator, InvestigationStore store, OutsidePermission permission, Lessons lessons, ToolBox gateway,
            AgentProperties properties, JsonMapper json) {
        this.investigator = investigator;
        this.store = store;
        this.permission = permission;
        this.lessons = lessons;
        this.gateway = gateway;
        this.properties = properties;
        this.json = json;
        this.prices = Prices.parse(properties.prices());
    }

    @EventListener(ApplicationReadyEvent.class)
    void failInterruptedRuns() {
        int count = store.failInterrupted();
        if (count > 0) log.warn("Marked {} interrupted investigations as failed", count);
    }

    /** Starts in the background. Empty if the same alert is already being investigated. */
    Optional<UUID> start(Alert alert, String alertKey, Strategy strategy, boolean useKnowledge, boolean useLessons,
            boolean proposeActions) {
        var id = UUID.randomUUID();
        if (!store.start(id, alert, alertKey, strategy, properties.modelName(), properties.modelOutside())) return Optional.empty();
        if (properties.modelOutside()) {
            waiting.submit(() -> askThenRun(id, alert, strategy, useKnowledge, useLessons, proposeActions));
        } else {
            workers.submit(() -> run(id, alert, strategy, useKnowledge, useLessons, proposeActions));
        }
        return Optional.of(id);
    }

    /** Nothing is read or sent until a person agrees. */
    private void askThenRun(UUID id, Alert alert, Strategy strategy, boolean useKnowledge, boolean useLessons,
            boolean proposeActions) {
        try {
            String refusal = permission.await(id);
            if (refusal != null) {
                log.info("Investigation {} did not start: {}", id, refusal);
                store.decline(id, refusal);
                return;
            }
            workers.submit(() -> {
                store.permitted(id);
                run(id, alert, strategy, useKnowledge, useLessons, proposeActions);
            });
        } catch (RuntimeException e) {
            log.error("Investigation {} could not ask for permission", id, e);
            store.fail(id, "Could not ask for permission: " + e.getMessage());
        }
    }

    private void run(UUID id, Alert alert, Strategy strategy, boolean useKnowledge, boolean useLessons,
            boolean proposeActions) {
        var seq = new AtomicInteger();
        var recorder = new Recorder() {
            @Override
            public void step(String kind, String name, String evidence, String request, String response, long latency) {
                store.addStep(id, seq.incrementAndGet(), kind, name, evidence, request, response, latency);
            }

            @Override
            public void used(Tokens tokens) {
                store.addUsage(id, tokens, prices == null ? null : prices.cost(tokens));
            }
        };
        try {
            var outcome = investigator.investigate(id.toString(), alert, strategy, useKnowledge,
                    useLessons ? lessons.recall(alert) : "", recorder);
            var action = outcome.diagnosis().proposedAction();
            if (proposeActions && action != null && outcome.diagnosis().status() == Status.DIAGNOSED) {
                propose(id, action, recorder);
            }
            store.finish(id, outcome);
            log.info("Investigation {} finished: {} {}", id, outcome.diagnosis().status(), outcome.diagnosis().faultType());
        } catch (Exception e) {
            log.error("Investigation {} failed", id, e);
            store.fail(id, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Sends the action to the gateway, which holds it until a person approves. A failure here keeps the diagnosis. */
    private void propose(UUID id, Action action, Recorder recorder) {
        long start = System.nanoTime();
        String answer;
        try {
            answer = gateway.call(action.tool(), action.arguments(), Map.of("investigationId", id.toString())).text();
        } catch (ToolCallException e) {
            answer = "ERROR: " + e.getMessage();
        }
        recorder.step("ACTION", action.tool(), null, json.writeValueAsString(action.arguments()), answer,
                (System.nanoTime() - start) / 1_000_000);
    }

    @PreDestroy
    void stop() {
        waiting.shutdownNow();
        workers.shutdownNow();
    }
}
