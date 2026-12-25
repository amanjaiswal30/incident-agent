package dev.incidentagent.agent;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.llm.ModelChoice;
import dev.incidentagent.agent.web.UiSettings;
import dev.incidentagent.mcp.RemoteTools;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.security.BearerTokenFilter;
import dev.incidentagent.security.Secrets;
import dev.incidentagent.team.Teams;
import jakarta.servlet.Filter;
import java.util.Map;
import java.util.Set;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.MapPropertySource;

/**
 * Starts the agent service. It chooses the model first, because Spring AI needs to know it before anything else is
 * created.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableConfigurationProperties(Teams.class)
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
        return new RemoteTools(properties.gatewayUrl(), properties.gatewayTimeout(), properties.gatewayToken());
    }

    /** The page itself is open. Everything it shows needs the token, and so does starting an investigation. */
    @Bean
    Filter apiAccess(AgentProperties properties) {
        return new BearerTokenFilter(properties.apiToken(), Set.of("", "/", "/index.html", "/style.css", "/app.js", "/analytics.js", "/report.js", UiSettings.PATH)::contains);
    }

    @Bean
    @Profile("prod")
    Object requireStrongSecrets(AgentProperties properties, @Value("${spring.datasource.password}") String database) {
        Secrets.requireStrong(Map.of("AGENT_API_TOKEN", properties.apiToken(), "GATEWAY_TOKEN", properties.gatewayToken(),
                "AGENT_DB_PASSWORD", database));
        return "checked";
    }
}
