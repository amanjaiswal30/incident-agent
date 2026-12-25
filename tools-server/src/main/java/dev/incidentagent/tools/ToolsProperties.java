package dev.incidentagent.tools;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The values and their explanations are in tools-server/config/tools.yml. Addresses and secrets come from the environment.
 *
 * @param accessToken    what the gateway must send; empty turns the check off
 * @param managementUrls actuator base URL of each service that can be restarted
 */
@Validated
@ConfigurationProperties(prefix = "tools", ignoreUnknownFields = false)
public record ToolsProperties(String accessToken, boolean adminEnabled, @Valid @NotNull Kafka kafka,
        @Valid @NotNull Prometheus prometheus, @Valid @NotNull Logs logs, @Valid @NotNull DatabaseView database,
        @NotNull Path runtimeDir, @NotNull Path knowledgeDir, @NotEmpty Map<String, String> managementUrls,
        @NotBlank String skipService, @Positive int defaultMinutes, @Positive int maxMinutes,
        @NotNull Duration checkTimeout, @Positive int maxMetricPoints, @Positive int maxRecordLength, @Positive int knowledgeResults,
        @Valid @NotEmpty List<Metric> metrics) {

    public record Kafka(@NotBlank String bootstrapServers, @NotBlank String group, @NotBlank String topic,
            @NotNull Duration timeout) {
    }

    public record Prometheus(@NotBlank String url, @NotNull Duration step, @NotNull Duration timeout) {
    }

    public record Logs(@Positive int tailBytes, @Positive int maxKinds, @Positive int maxLineLength) {
    }

    /** @param hiddenUsers and hiddenApplications: whose sessions aren't shown */
    public record DatabaseView(@NotEmpty List<String> tables, @Positive int maxSessions, @NotEmpty List<String> hiddenUsers,
            @NotEmpty List<String> hiddenApplications) {
    }

    public record Metric(@NotBlank String name, @NotBlank String description, @NotBlank String query) {
    }
}
