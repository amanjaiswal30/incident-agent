package dev.incidentagent.agent;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The values and their explanations are in config/agent.yml. Addresses and secrets come from the environment, and
 * {@link ModelChoice} fills in the model.
 *
 * @param gatewayToken     sent to the gateway
 * @param publicGatewayUrl where a person's browser finds the gateway
 * @param apiToken         what callers of this service must send; empty turns the check off
 */
@Validated
@ConfigurationProperties(prefix = "agent", ignoreUnknownFields = false)
public record AgentProperties(@NotBlank String gatewayUrl, String gatewayToken, @NotNull Duration gatewayTimeout,
        @NotBlank String publicGatewayUrl, String apiToken, @Valid @NotNull Model model, @Valid @NotNull Limits limits,
        @Valid @NotNull Queue queue, @NotNull @PositiveOrZero BigDecimal dailyBudgetUsd, @NotNull Duration repeatAfter,
        @Valid @NotNull Permission permission, @Positive int maxLessons, @NotNull Duration retention,
        boolean evaluationsEnabled, @DefaultValue @Valid List<Price> prices, @Valid @NotNull Checks checks,
        @Valid @NotNull SystemProfile system) {

    /**
     * @param reasoningEffort sent to the model when set. Some OpenAI models accept tools on the Chat Completions API
     *                        only when it is "none"; others reject the setting
     * @param prices          see {@link Prices#of}
     * @param outside         true if the model runs outside this machine, so each investigation needs permission
     */
    public record Model(@NotBlank String name, String reasoningEffort, String prices, String host, boolean outside,
            boolean local) {
    }

    public record Limits(@Positive int maxToolCalls, @Positive int maxTokens, @NotNull Duration maxDuration,
            @NotNull Duration localMaxDuration, @Positive int maxResultLength, @PositiveOrZero int maxRejections,
            @Positive int extraTurns) {
    }

    public record Queue(@Positive int workers, @Positive int maxWaiting, @Positive int maxAttempts,
            @NotNull Duration lease, @NotNull Duration poll, @NotNull Duration shutdownWait) {
    }

    public record Permission(@NotNull Duration poll, @NotNull Duration maxWait) {
    }

    /** US dollars per million tokens. */
    public record Price(@NotBlank String model, @NotNull @PositiveOrZero BigDecimal input,
            @NotNull @PositiveOrZero BigDecimal cachedInput, @NotNull @PositiveOrZero BigDecimal cacheWrite,
            @NotNull @PositiveOrZero BigDecimal output) {
    }

    /** What is collected before the model is asked, for each {@link Strategy}. */
    public record Checks(@Valid @NotEmpty List<Call> agent, @Valid @NotEmpty List<Call> singlePrompt,
            @Valid @NotEmpty List<Call> script) {
    }

    public record Call(@NotBlank String tool, Map<String, Object> args) {

        public Call {
            args = args == null ? Map.of() : args;
        }
    }

    Duration maxDuration() {
        return model.local() ? limits.localMaxDuration() : limits.maxDuration();
    }
}
