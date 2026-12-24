package dev.incidentagent.agent;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Limits for one investigation. When any of them is reached, the model gets one last call and must
 * submit a diagnosis from what it already has.
 *
 * @param prices          see {@link Prices#parse}; empty if not known
 * @param modelHost       where the model runs
 * @param modelOutside    true if that is outside this machine, so each investigation needs permission
 * @param reasoningEffort sent to the model when set. Some OpenAI models accept tools on the Chat
 *                        Completions API only when it is "none"; others reject the setting
 */
@ConfigurationProperties("agent")
public record AgentProperties(String gatewayUrl, String modelName, String reasoningEffort, String prices, String modelHost,
        boolean modelOutside, int maxToolCalls, int maxTokens,
        Duration maxDuration, int maxResultLength) {
}
