package dev.incidentagent.agent.source;

import dev.incidentagent.mcp.SourceNames;
import java.util.List;
import java.util.Map;

/** Where a tool looks. Used to skip a source that is down, and to show a person what was checked and what wasn't. */
public final class Source {

    private static final Map<String, String> OF = Map.of("search_logs", SourceNames.LOGS, "get_consumer_group", SourceNames.KAFKA, "peek_record", SourceNames.KAFKA,
            "query_metric", SourceNames.PROMETHEUS, "list_changes", SourceNames.CHANGES, "inspect_database", SourceNames.POSTGRES,
            "search_knowledge", SourceNames.ARTICLES);
    public static final List<String> ALL = SourceNames.ALL;

    private Source() {
    }

    /** A tool that isn't in the list, because it was added later, is its own source. */
    public static String of(String tool) {
        return OF.getOrDefault(tool, tool);
    }
}
