package dev.incidentagent.agent;

import java.util.List;
import java.util.Map;

/** Where a tool looks. Used to skip a source that is down, and to show a person what was checked and what wasn't. */
final class Source {

    private static final Map<String, String> OF = Map.of("search_logs", "Logs", "get_consumer_group", "Kafka", "peek_record", "Kafka",
            "query_metric", "Prometheus", "list_changes", "Change history", "inspect_database", "Postgres",
            "search_knowledge", "Runbook articles");
    static final List<String> ALL = List.of("Logs", "Kafka", "Prometheus", "Change history", "Postgres", "Runbook articles");

    private Source() {
    }

    /** A tool that isn't in the list, because it was added later, is its own source. */
    static String of(String tool) {
        return OF.getOrDefault(tool, tool);
    }
}
