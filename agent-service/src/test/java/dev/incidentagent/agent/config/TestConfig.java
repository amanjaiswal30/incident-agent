package dev.incidentagent.agent.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.bind.BindHandler;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.NoUnboundElementsBindHandler;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;

/** The real config file with a few values replaced, so a mistake in the file fails the tests. */
public final class TestConfig {

    private TestConfig() {
    }

    public static AgentProperties with(Map<String, Object> changes) {
        try {
            var file = new YamlPropertySourceLoader().load("agent", new ClassPathResource("defaults/agent.yml")).get(0);
            var runbooks = new YamlPropertySourceLoader().load("runbooks", new ClassPathResource("defaults/runbooks.yml")).get(0);
            var values = new HashMap<String, Object>(Map.of("agent.gateway-url", "unused", "agent.public-gateway-url", "unused",
                    "agent.model.name", "scripted", "agent.model.host", "api.example.com"));
            values.putAll(changes);
            var sources = ConfigurationPropertySources.from(List.of(new MapPropertySource("test", values), file, runbooks));
            return new Binder(sources, null, ApplicationConversionService.getSharedInstance())
                    .bind("agent", Bindable.of(AgentProperties.class), new NoUnboundElementsBindHandler(BindHandler.DEFAULT, source -> true)).get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
