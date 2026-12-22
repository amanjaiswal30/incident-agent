package dev.incidentagent.agent;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Limits for one investigation. When any of them is reached, the model gets one last call and must
 * submit a diagnosis from what it already has.
 */
@ConfigurationProperties("agent")
public record AgentProperties(String gatewayUrl, String modelName, int maxToolCalls, int maxTokens,
        Duration maxDuration, int maxResultLength) {
}
