package dev.incidentagent.tools;

import dev.incidentagent.mcp.BearerTokenFilter;
import dev.incidentagent.mcp.Secrets;
import dev.incidentagent.mcp.Teams;
import jakarta.servlet.Filter;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableConfigurationProperties(Teams.class)
public class ToolsServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ToolsServerApplication.class, args);
    }

    /** Only the gateway knows the token, so nothing else can skip the approval step. */
    @Bean
    Filter gatewayAccess(ToolsProperties properties) {
        return new BearerTokenFilter(properties.accessToken(), path -> false);
    }

    @Bean
    @Profile("prod")
    Object requireStrongSecrets(ToolsProperties properties, @Value("${spring.datasource.password}") String database) {
        Secrets.requireStrong(Map.of("TOOLS_TOKEN", properties.accessToken(), "TOOLS_DB_PASSWORD", database));
        return "checked";
    }
}
