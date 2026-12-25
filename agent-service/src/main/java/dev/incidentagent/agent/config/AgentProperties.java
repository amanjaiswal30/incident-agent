package dev.incidentagent.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The values and their explanations are in agent-service/config/agent.yml. Addresses and secrets come from the environment, and
 * the class ModelChoice fills in the model.
 *
 * @param gatewayToken     sent to the gateway
 * @param publicGatewayUrl where a person's browser finds the gateway
 * @param apiToken         what callers of this service must send; empty turns the check off
 */
@Validated
@ConfigurationProperties(prefix = "agent", ignoreUnknownFields = false)
public record AgentProperties(@NotBlank String gatewayUrl, String gatewayToken, @NotNull Duration gatewayTimeout,
        @NotBlank String publicGatewayUrl, String apiToken, @Valid @NotNull ModelSettings model, @Valid @NotNull Limits limits,
        @Valid @NotNull QueueSettings queue, @NotNull @PositiveOrZero BigDecimal dailyBudgetUsd, @NotNull Duration repeatAfter,
        @Valid @NotNull PermissionSettings permission, @Valid @NotNull FollowUpSettings followUp,
        @Valid @NotNull SourceCheckSettings sourceChecks, @Positive int maxLessons, @NotNull Duration retention,
        boolean evaluationsEnabled, @DefaultValue @Valid List<ModelPrice> prices, @Valid @NotNull OpeningChecks checks,
        @Valid @NotNull SystemProfile system,
        @DefaultValue @Valid List<Runbook> runbooks) {

    /** A cause that isn't a fault type could never be matched, so a typing mistake stops the service at start. */
    public AgentProperties {
        for (Runbook runbook : runbooks) {
            for (RunbookStep step : runbook.steps()) {
                for (String cause : step.causes()) {
                    if (!system.faultNames().contains(cause)) {
                        throw new IllegalArgumentException("Runbook %s names the unknown cause %s".formatted(runbook.alert(), cause));
                    }
                }
            }
        }
    }

    /**
     * The same settings with less help, for an evaluation that asks what the agent does with a cause nobody prepared it for.
     *
     * @param cause    the runbook steps that cover it are left out; null changes nothing
     * @param unlisted also leave it out of the fault types the model can choose from
     */
    public AgentProperties hiding(String cause, boolean unlisted) {
        if (cause == null) return this;
        return new AgentProperties(gatewayUrl, gatewayToken, gatewayTimeout, publicGatewayUrl, apiToken, model, limits, queue,
                dailyBudgetUsd, repeatAfter, permission, followUp, sourceChecks, maxLessons, retention, evaluationsEnabled, prices,
                checks, unlisted ? system.withoutFaultType(cause) : system,
                runbooks.stream().map(runbook -> runbook.withoutCause(cause)).filter(Objects::nonNull).toList());
    }

    /** Null if this alert has no runbook. */
    public Runbook runbookFor(String alertName) {
        return runbooks.stream().filter(runbook -> runbook.alert().equals(alertName)).findFirst().orElse(null);
    }

    /** A model on this machine is slower, so it gets more time. */
    public Duration maxDuration() {
        return model.local() ? limits.localMaxDuration() : limits.maxDuration();
    }
}
