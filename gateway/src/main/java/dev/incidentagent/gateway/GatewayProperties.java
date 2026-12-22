package dev.incidentagent.gateway;

import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param writeTools    tools that need approval; a tool that is neither read-only nor listed here is refused
 * @param approverToken shared secret a person sends with a decision; the agent doesn't have it
 */
@ConfigurationProperties("gateway")
public record GatewayProperties(String toolsUrl, Duration approvalTtl, Set<String> writeTools, String approverToken) {
}
