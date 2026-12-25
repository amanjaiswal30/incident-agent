package dev.incidentagent.agent.source;

import dev.incidentagent.mcp.SourceNames;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.Unavailable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Which sources answered when they were all asked at once.
 *
 * @param known false if this says nothing about the live sources, for example during a recorded case
 * @param down  the reason for each source that didn't answer. If the tools server is in it, nothing could be asked
 */
public record SourceReport(boolean known, Map<String, String> down) {

    public static final String TOOL = "check_sources";

    /** Asks once more if something seems to be down, because many failures last only a moment. */
    public static SourceReport ask(ToolBox gateway) {
        var first = askOnce(gateway);
        return first.down().isEmpty() ? first : askOnce(gateway);
    }

    private static SourceReport askOnce(ToolBox gateway) {
        try {
            var answer = gateway.call(TOOL, Map.of(), Map.of());
            return parse(answer.text(), answer.isError());
        } catch (ToolCallException e) {
            return new SourceReport(true, Map.of(Unavailable.TOOLS_SERVER, "The gateway did not answer. " + e.getMessage()));
        }
    }

    static SourceReport parse(String text, boolean error) {
        if (Unavailable.isEverything(text)) {
            return new SourceReport(true, Map.of(Unavailable.TOOLS_SERVER, text.substring(text.indexOf(". ") + 2)));
        }
        var down = new LinkedHashMap<String, String>();
        boolean known = false;
        for (String line : error ? new String[0] : text.split("\n")) {
            String[] parts = line.split(": ", 2);
            if (parts.length < 2 || !SourceNames.ALL.contains(parts[0])) continue;
            known = true;
            if (!parts[1].equals("ok")) down.put(parts[0], parts[1].replaceFirst("^down, ", ""));
        }
        return new SourceReport(known, down);
    }

    public boolean nothingAnswers() {
        return down.containsKey(Unavailable.TOOLS_SERVER) || down.keySet().containsAll(SourceNames.ALL);
    }

    public String describe() {
        if (!known) return "Not checked: the tools work on a recorded case, or they don't support this check.";
        if (down.isEmpty()) return "Every source answers.";
        return down.entrySet().stream().map(entry -> entry.getKey() + " does not answer: " + entry.getValue()).collect(Collectors.joining("\n"));
    }
}
