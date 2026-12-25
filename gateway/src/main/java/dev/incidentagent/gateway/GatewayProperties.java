package dev.incidentagent.gateway;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The values and their explanations are in gateway/config/gateway.yml. Addresses and secrets come from the environment.
 *
 * @param trustedDestinations model addresses that need no approval
 * @param toolsToken    sent to the tools server
 * @param accessToken   what the agent must send; empty turns the check off
 * @param approverToken shared secret a person sends with a decision; the agent doesn't have it
 */
@Validated
@ConfigurationProperties(prefix = "gateway", ignoreUnknownFields = false)
public record GatewayProperties(@NotBlank String toolsUrl, String toolsToken, @NotNull Duration toolsTimeout,
        String accessToken, @NotBlank String approverToken, @NotBlank String uiOrigin, @NotNull Outside outside,
        @NotNull List<@Pattern(regexp = "[a-z0-9]([a-z0-9.-]*[a-z0-9])?", message = "must be a host name in lower case, without http:// or a port") String> trustedDestinations,
        @NotNull Duration approvalTtl,
        @NotNull Duration stuckAfter, boolean openReads, @NotEmpty Set<String> writeTools,
        @DefaultValue List<String> redact) {

    /** Whether a person may allow data to leave this machine. */
    public enum Outside { ASK, NEVER }
}
