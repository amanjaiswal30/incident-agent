package dev.incidentagent.agent.followup;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.config.FollowUpSettings;
import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.store.FollowUpState;
import dev.incidentagent.agent.store.FollowUpStore;
import dev.incidentagent.agent.store.InvestigationStore;
import dev.incidentagent.agent.store.OpenFollowUp;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.ToolResult;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * What happens after an action was proposed: wait for the person, then check whether the alert really cleared. If it
 * didn't, a new round starts that knows what was tried, and every new action needs a new approval.
 */
@Component
public class FollowUps {

    private static final Logger log = LoggerFactory.getLogger(FollowUps.class);

    private final FollowUpStore store;
    private final InvestigationStore investigations;
    private final ToolBox gateway;
    private final Paging paging;
    private final FollowUpSettings settings;

    public FollowUps(FollowUpStore store, InvestigationStore investigations, ToolBox gateway, Paging paging, AgentProperties properties) {
        this.store = store;
        this.investigations = investigations;
        this.gateway = gateway;
        this.paging = paging;
        this.settings = properties.followUp();
    }

    /** Looks at every open follow-up once. Called again and again, so no thread waits for a person. */
    public void check() {
        for (OpenFollowUp open : store.openFollowUps()) {
            try {
                check(open);
            } catch (ToolCallException e) {
                log.info("Follow-up of {} has to wait: {}", open.id(), e.getMessage());
            }
        }
    }

    private void check(OpenFollowUp open) {
        if (open.state() == FollowUpState.WAITING_FOR_APPROVAL) {
            var decided = decision(open);
            if (decided != null) {
                store.followUp(open.id(), decided);
                investigations.addStep(open.id(), "FOLLOW_UP", decided.name(), null, open.action().tool(), explain(decided), 0);
                return;
            }
        }
        Boolean firing = firing(open.alert());
        if (firing == null) {
            // Waiting forever would hide that nobody knows. An unanswered question is no reason for another action either.
            if (open.state() == FollowUpState.VERIFYING && passed(open.since(), settings.verifyFor().multipliedBy(2))) {
                store.followUp(open.id(), FollowUpState.NOT_VERIFIED);
                investigations.addStep(open.id(), "FOLLOW_UP", FollowUpState.NOT_VERIFIED.name(), null, Alert.CHECK_TOOL, explain(FollowUpState.NOT_VERIFIED), 0);
                page(open, "A fix was approved and ran, but Prometheus doesn't answer, so the agent can't tell whether it helped.");
            }
            return;
        }
        // One quiet moment proves little, for example while a service restarts.
        var clearSince = firing ? null : open.clearSince() == null ? Instant.now() : open.clearSince();
        store.clearSince(open.id(), clearSince);
        if (clearSince != null && passed(clearSince, settings.stableFor())) {
            var end = open.state() == FollowUpState.VERIFYING ? FollowUpState.RESOLVED : FollowUpState.CLEARED_ALONE;
            store.followUp(open.id(), end);
            investigations.addStep(open.id(), "FOLLOW_UP", end.name(), null, Alert.CHECK_TOOL, explain(end), 0);
        } else if (firing && open.state() == FollowUpState.VERIFYING && passed(open.since(), settings.verifyFor())) {
            notResolved(open);
        }
    }

    private void notResolved(OpenFollowUp open) {
        investigations.addStep(open.id(), "FOLLOW_UP", FollowUpState.NOT_RESOLVED.name(), null, Alert.CHECK_TOOL, explain(FollowUpState.NOT_RESOLVED), 0);
        if (open.round() < settings.maxRounds()) {
            store.nextRound(open.id(), UUID.randomUUID());
            return;
        }
        store.followUp(open.id(), FollowUpState.NOT_RESOLVED);
        page(open, "%d fixes were approved and none of them helped. The agent has stopped.".formatted(open.round()));
    }

    private void page(OpenFollowUp open, String reason) {
        var page = paging.onCall(reason);
        if (page.team() != null) {
            paging.send(open.incident(), open.alert(), open.diagnosis(), page, (kind, name, evidence, request, response, ms) ->
                    investigations.addStep(open.id(), kind, name, evidence, request, response, ms));
        }
    }

    /** Null while nobody has decided. Asking for the same action again never runs it; the gateway returns its state. */
    private FollowUpState decision(OpenFollowUp open) {
        var answer = gateway.call(open.action().tool(), open.action().arguments(), Map.of("investigationId", open.id().toString()));
        if (answer.isError()) return null; // The kill switch is on. The request itself still exists.
        return state(answer.text());
    }

    static FollowUpState state(String answer) {
        return switch (answer.split(" ", 2)[0]) {
            case "ALREADY_EXECUTED" -> FollowUpState.VERIFYING;
            case "ALREADY_REJECTED" -> FollowUpState.REJECTED;
            case "ALREADY_EXPIRED" -> FollowUpState.EXPIRED;
            case "ALREADY_FAILED" -> FollowUpState.FAILED;
            case "ALREADY_UNKNOWN" -> FollowUpState.UNKNOWN;
            default -> null;
        };
    }

    /** Null if it can't be told. */
    private Boolean firing(Alert alert) {
        ToolResult answer;
        try {
            answer = gateway.call(Alert.CHECK_TOOL, Map.of("alert", alert.name()), Map.of());
        } catch (ToolCallException e) {
            return null;
        }
        if (answer.isError()) return null;
        return answer.text().contains("state=firing") ? Boolean.TRUE : answer.text().contains("state=clear") ? Boolean.FALSE : null;
    }

    private String explain(FollowUpState state) {
        return switch (state) {
            case VERIFYING -> "The action ran. Checking whether the alert clears.";
            case RESOLVED -> "The alert cleared after the action and stayed clear.";
            case NOT_RESOLVED -> "The alert is still firing " + settings.verifyFor().toMinutes() + " minutes after the action.";
            case NOT_VERIFIED -> "Prometheus did not answer, so it is not known whether the action helped. Check by hand.";
            case CLEARED_ALONE -> "The alert cleared before anyone approved the action.";
            case REJECTED -> "A person rejected the action. The agent doesn't propose another one.";
            case EXPIRED -> "Nobody decided in time.";
            case FAILED -> "The action could not be run. The approval shows why.";
            case UNKNOWN -> "It is not known whether the action ran. Check by hand.";
            case WAITING_FOR_APPROVAL -> "";
        };
    }

    private static boolean passed(Instant since, Duration time) {
        return since.plus(time).isBefore(Instant.now());
    }
}
