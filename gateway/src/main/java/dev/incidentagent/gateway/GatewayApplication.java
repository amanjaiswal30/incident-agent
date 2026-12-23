package dev.incidentagent.gateway;

import dev.incidentagent.mcp.RemoteTools;
import dev.incidentagent.mcp.ToolBox;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }

    @Bean(destroyMethod = "close")
    ToolBox toolsServer(GatewayProperties properties) {
        return new RemoteTools(properties.toolsUrl(), Duration.ofSeconds(25));
    }

    /** Offers every tool of the tools server under the same name, with the policy in front of it. */
    @Bean
    List<SyncToolSpecification> guardedTools(ToolBox toolsServer, ToolPolicy policy) {
        var tools = new ArrayList<>(toolsServer.list());
        tools.add(OutsideModel.tool());
        return tools.stream().map(tool -> {
            boolean readOnly = tool.annotations() != null && Boolean.TRUE.equals(tool.annotations().readOnlyHint());
            // A tool must say that it stays inside. Without that it counts as reaching outside and needs approval.
            boolean inside = tool.annotations() != null && Boolean.FALSE.equals(tool.annotations().openWorldHint());
            return SyncToolSpecification.builder().tool(tool).callHandler((exchange, request) -> {
                var result = policy.handle(tool.name(), readOnly, inside, request.arguments(), request.meta());
                return CallToolResult.builder().addTextContent(result.text()).isError(result.isError()).build();
            }).build();
        }).toList();
    }
}
