package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotBlank;

/**
 * @param reasoningEffort sent to the model when set. Some OpenAI models accept tools on the Chat Completions API
 *                        only when it is "none"; others reject the setting
 * @param prices          "listed", or four numbers. See the class Prices
 * @param outside         true if the model runs outside this machine, so each investigation needs permission
 */
public record ModelSettings(@NotBlank String name, String reasoningEffort, String prices, String host, boolean outside,
        boolean local) {
}
