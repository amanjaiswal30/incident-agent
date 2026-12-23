package dev.incidentagent.agent;

import dev.incidentagent.mcp.RemoteTools;
import dev.incidentagent.mcp.ToolBox;
import java.time.Duration;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;

@SpringBootApplication
@ConfigurationPropertiesScan
public class AgentApplication {

    public static void main(String[] args) {
        var choice = ModelChoice.from(System.getenv());
        var application = new SpringApplication(AgentApplication.class);
        application.addInitializers(context -> context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("modelChoice", choice.properties())));
        application.run(args);
        LoggerFactory.getLogger(AgentApplication.class).info("Using {}", choice.describe());
    }

    /** The agent's only route to any tool. It has no address for the tools server itself. */
    @Bean(destroyMethod = "close")
    ToolBox gateway(AgentProperties properties) {
        return new RemoteTools(properties.gatewayUrl(), Duration.ofSeconds(30));
    }
}
