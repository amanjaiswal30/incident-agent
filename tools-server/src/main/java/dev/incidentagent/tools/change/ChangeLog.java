package dev.incidentagent.tools.change;

import dev.incidentagent.tools.config.ToolsProperties;
import dev.incidentagent.tools.telemetry.data.Change;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Changes one setting of a service, and keeps a history so a change can be found and undone. */
@Component
public class ChangeLog {

    private final Path dir;
    private final Set<String> services;
    private final JsonMapper json;

    public ChangeLog(ToolsProperties properties, JsonMapper json) {
        this.dir = properties.runtimeDir().resolve("config");
        this.services = properties.managementUrls().keySet();
        this.json = json;
    }

    public synchronized List<Change> all() {
        Path file = dir.resolve("changes.jsonl");
        if (!Files.exists(file)) return List.of();
        try {
            return Files.readAllLines(file).stream().map(line -> json.readValue(line, Change.class)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Takes effect when the service next starts. A null value removes the setting. */
    public synchronized Change set(String service, String setting, String value, String summary) {
        try {
            Files.createDirectories(dir);
            Path file = file(service);
            var settings = new Properties();
            if (Files.exists(file)) {
                try (var in = Files.newBufferedReader(file)) {
                    settings.load(in);
                }
            }
            String old = settings.getProperty(setting);
            if (value == null) settings.remove(setting);
            else settings.setProperty(setting, value);
            try (var out = Files.newBufferedWriter(file)) {
                settings.store(out, null);
            }
            return append(service, setting, old, value, summary);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Records a change that was made elsewhere and can't be undone from here. */
    public synchronized Change note(String service, String summary) {
        try {
            Files.createDirectories(dir);
            return append(service, null, null, null, summary);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized Change rollBack(String id) {
        var change = all().stream().filter(c -> c.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No change with ID " + id));
        if (change.setting() == null) {
            throw new IllegalArgumentException("Change " + id + " was made outside this system and can't be undone here");
        }
        String current = current(change.service(), change.setting());
        if (!Objects.equals(current, change.newValue())) {
            throw new IllegalArgumentException("%s was changed again after %s, so undoing it would also undo the newer change"
                    .formatted(change.setting(), id));
        }
        return set(change.service(), change.setting(), change.oldValue(), "Rolled back " + id);
    }

    private String current(String service, String setting) {
        Path file = file(service);
        if (!Files.exists(file)) return null;
        var settings = new Properties();
        try (var in = Files.newBufferedReader(file)) {
            settings.load(in);
            return settings.getProperty(setting);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Only known names become file names, so a name such as "../x" can't point somewhere else. */
    private Path file(String service) {
        if (service == null || !services.contains(service)) {
            throw new IllegalArgumentException("Unknown service " + service + ". Known: " + services);
        }
        return dir.resolve(service + ".properties");
    }

    public synchronized void clear() {
        if (!Files.isDirectory(dir)) return;
        try (var files = Files.newDirectoryStream(dir)) {
            for (Path file : files) Files.delete(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Change append(String service, String setting, String old, String value, String summary) throws IOException {
        var change = new Change("chg-" + UUID.randomUUID().toString().substring(0, 6), Instant.now(), service,
                setting, old, value, summary);
        Files.writeString(dir.resolve("changes.jsonl"), json.writeValueAsString(change) + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return change;
    }
}
