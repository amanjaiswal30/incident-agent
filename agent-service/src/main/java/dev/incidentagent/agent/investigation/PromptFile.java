package dev.incidentagent.agent.investigation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Reads a text from src/main/resources/prompts. A missing file stops the service at start. */
final class PromptFile {

    private PromptFile() {
    }

    static String read(String name) {
        try (var in = PromptFile.class.getResourceAsStream("/prompts/" + name)) {
            if (in == null) throw new IllegalStateException("There is no prompt " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
