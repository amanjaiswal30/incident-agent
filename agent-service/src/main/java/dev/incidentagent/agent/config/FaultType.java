package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotBlank;

/**
 * One kind of fault the agent can name.
 *
 * @param name used in answers and scores
 * @param meaning explained to the model
 */
public record FaultType(@NotBlank String name, @NotBlank String meaning) {
}
