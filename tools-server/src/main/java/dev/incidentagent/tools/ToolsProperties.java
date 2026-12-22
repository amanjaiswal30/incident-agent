package dev.incidentagent.tools;

import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param managementUrls actuator base URL of each service that can be restarted
 */
@ConfigurationProperties("tools")
public record ToolsProperties(String kafkaBootstrapServers, String prometheusUrl, Path runtimeDir,
        Path knowledgeDir, Map<String, String> managementUrls) {
}
