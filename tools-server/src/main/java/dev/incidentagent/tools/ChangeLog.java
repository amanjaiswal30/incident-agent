package dev.incidentagent.tools;

import dev.incidentagent.tools.Telemetry.Change;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Changes one setting of a service, and keeps a history so a change can be found and undone. */
@Component
class ChangeLog {

    private final Path dir;
    private final JsonMapper json;

    ChangeLog(ToolsProperties properties, JsonMapper json) {
        this.dir = properties.runtimeDir().resolve("config");
        this.json = json;
    }

    synchronized List<Change> all() {
        Path file = dir.resolve("changes.jsonl");
        if (!Files.exists(file)) return List.of();
        try {
            return Files.readAllLines(file).stream().map(line -> json.readValue(line, Change.class)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Takes effect when the service next starts. A null value removes the setting. */
    synchronized Change set(String service, String setting, String value, String summary) {
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve(service + ".properties");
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
    synchronized Change note(String service, String summary) {
        try {
            Files.createDirectories(dir);
            return append(service, null, null, null, summary);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    synchronized Change rollBack(String id) {
        var change = all().stream().filter(c -> c.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No change with ID " + id));
        if (change.setting() == null) {
            throw new IllegalArgumentException("Change " + id + " was made outside this system and can't be undone here");
        }
        return set(change.service(), change.setting(), change.oldValue(), "Rolled back " + id);
    }

    synchronized void clear() {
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
