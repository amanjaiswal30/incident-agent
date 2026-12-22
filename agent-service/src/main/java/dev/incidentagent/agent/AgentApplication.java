package dev.incidentagent.agent;

import dev.incidentagent.mcp.RemoteTools;
import dev.incidentagent.mcp.ToolBox;
import java.time.Duration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class AgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }

    /** The agent's only route to any tool. It has no address for the tools server itself. */
    @Bean(destroyMethod = "close")
    ToolBox gateway(AgentProperties properties) {
        return new RemoteTools(properties.gatewayUrl(), Duration.ofSeconds(30));
    }
}
