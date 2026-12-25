package dev.incidentagent.security;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Refuses to start a production service with missing, short or published secrets. */
public final class Secrets {

    static final int MIN_LENGTH = 16;
    private static final Set<String> PUBLISHED = Set.of("local-demo", "demo", "agent", "gateway", "tools");

    private Secrets() {
    }

    /** @param secrets environment variable name to value; the message names variables and never shows values */
    public static void requireStrong(Map<String, String> secrets) {
        var weak = new TreeMap<>(secrets).entrySet().stream()
                .filter(e -> e.getValue() == null || e.getValue().length() < MIN_LENGTH || PUBLISHED.contains(e.getValue()))
                .map(Map.Entry::getKey).toList();
        if (!weak.isEmpty()) {
            throw new IllegalStateException("Production needs secrets of at least " + MIN_LENGTH + " characters. Set: "
                    + String.join(", ", weak));
        }
    }
}
