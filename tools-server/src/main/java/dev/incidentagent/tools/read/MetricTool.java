package dev.incidentagent.tools.read;

import dev.incidentagent.tools.telemetry.MetricCatalog;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declared in code and not with an annotation, because the names the model can choose from come from the config file. */
@Configuration
class MetricTool {

    @Bean
    List<SyncToolSpecification> metricTools(MetricQuery metrics, MetricCatalog catalog) {
        var schema = Map.<String, Object>of("type", "object", "required", List.of("name"), "properties", Map.of(
                "name", Map.of("type", "string", "description", "Metric name from the list", "enum", catalog.names()),
                "minutes", Map.of("type", "integer", "description", "How far back to look. Optional")));
        var tool = new Tool("query_metric", null, "Show how one metric changed over time. Metrics:\n" + catalog.describe(),
                schema, null, new ToolAnnotations(null, true, false, null, false, null), null, null);
        return List.of(SyncToolSpecification.builder().tool(tool).callHandler((exchange, request) -> {
            var args = request.arguments() == null ? Map.<String, Object>of() : request.arguments();
            try {
                String text = metrics.query(args.get("name") == null ? null : args.get("name").toString(), minutes(args.get("minutes")));
                return CallToolResult.builder().addTextContent(text).isError(false).build();
            } catch (RuntimeException e) {
                return CallToolResult.builder().addTextContent(String.valueOf(e.getMessage())).isError(true).build();
            }
        }).build());
    }

    /** Models sometimes send a number as text. */
    private static Integer minutes(Object value) {
        try {
            return value == null || value.toString().isBlank() ? null : (int) Double.parseDouble(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
