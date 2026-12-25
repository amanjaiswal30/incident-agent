package dev.incidentagent.tools.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.bind.BindHandler;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.NoUnboundElementsBindHandler;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;

/** The real config file with test addresses, so a mistake in the file fails the tests. */
public final class TestConfig {

    private TestConfig() {
    }

    public static ToolsProperties properties(Path runtimeDir) {
        try {
            var file = new YamlPropertySourceLoader().load("tools", new ClassPathResource("defaults/tools.yml")).get(0);
            var fixed = new MapPropertySource("fixed", Map.of("tools.kafka.bootstrap-servers", "unused",
                    "tools.prometheus.url", "unused", "tools.runtime-dir", runtimeDir.toString(), "tools.knowledge-dir", "unused",
                    "tools.management-urls.order-worker", "http://order-worker:9100"));
            return new Binder(ConfigurationPropertySources.from(List.of(file, fixed))).bind("tools", Bindable.of(ToolsProperties.class), new NoUnboundElementsBindHandler(BindHandler.DEFAULT, source -> true)).get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
