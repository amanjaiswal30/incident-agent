package dev.incidentagent.agent.config;

import jakarta.validation.constraints.NotBlank;

public record FaultType(@NotBlank String name, @NotBlank String meaning) {
}
