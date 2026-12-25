package dev.incidentagent.gateway;

import dev.incidentagent.gateway.approval.OutsideModel;
import dev.incidentagent.gateway.config.GatewayProperties;
import dev.incidentagent.gateway.policy.ToolPolicy;
import dev.incidentagent.mcp.RemoteTools;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.security.BearerTokenFilter;
import dev.incidentagent.security.Secrets;
import dev.incidentagent.team.Teams;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import jakarta.servlet.Filter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Starts the gateway, which stands between the agent and every tool. It offers the tools of the tools server under
 * its own address and checks each call.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableConfigurationProperties(Teams.class)
@EnableScheduling
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }

    @Bean(destroyMethod = "close")
    ToolBox toolsServer(GatewayProperties properties) {
        return new RemoteTools(properties.toolsUrl(), properties.toolsTimeout(), properties.toolsToken());
    }

    /** The agent sends its token to /mcp. People use /api, where decisions need the approver token. */
    @Bean
    Filter agentAccess(GatewayProperties properties) {
        return new BearerTokenFilter(properties.accessToken(), path -> path.startsWith("/api/"));
    }

    @Bean
    @Profile("prod")
    Object requireStrongSecrets(GatewayProperties properties, @Value("${spring.datasource.password}") String database) {
        Secrets.requireStrong(Map.of("APPROVER_TOKEN", properties.approverToken(), "GATEWAY_TOKEN", properties.accessToken(),
                "TOOLS_TOKEN", properties.toolsToken(), "GATEWAY_DB_PASSWORD", database));
        return "checked";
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
