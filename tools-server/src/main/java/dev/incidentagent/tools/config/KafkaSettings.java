package dev.incidentagent.tools.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;

public record KafkaSettings(@NotBlank String bootstrapServers, @NotBlank String group, @NotBlank String topic,
        @NotNull Duration timeout) {
}
