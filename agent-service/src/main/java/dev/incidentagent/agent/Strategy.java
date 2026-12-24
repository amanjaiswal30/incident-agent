package dev.incidentagent.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The three systems the evaluation compares. They differ only in how evidence is gathered. */
public enum Strategy {

    /** Three checks that nearly every incident needs, then the model chooses every tool call. */
    AGENT,
    /** Always the same thorough set of tool calls, then one conclusion. */
    SCRIPT,
    /** A small fixed bundle that a person might paste into a chat, then one conclusion. */
    SINGLE_PROMPT;

    record Call(String tool, Map<String, Object> args) {
    }

    List<Call> fixedCalls(Alert alert, boolean useKnowledge) {
        var calls = new ArrayList<Call>();
        calls.add(new Call("search_logs", Map.of("level", "ERROR")));
        calls.add(new Call("get_consumer_group", Map.of()));
        if (this == AGENT) {
            calls.add(new Call("list_changes", Map.of()));
            return calls;
        }
        if (this == SINGLE_PROMPT) {
            for (String metric : List.of("consumer_lag", "order_processing_ms", "api_requests_per_second")) {
                calls.add(new Call("query_metric", Map.of("name", metric)));
            }
            return calls;
        }
        calls.add(new Call("search_logs", Map.of("level", "WARN")));
        calls.add(new Call("list_changes", Map.of()));
        calls.add(new Call("inspect_database", Map.of()));
        for (String metric : List.of("consumer_lag", "committed_offset", "consumer_rebalances",
                "records_produced_per_second", "orders_processed_per_second", "order_processing_ms",
                "api_requests_per_second", "api_latency_ms", "api_threads_busy", "api_threads_max",
                "payment_calls_per_second", "payment_latency_ms", "cache_lookups_per_second", "redis_up",
                "redis_memory_mb", "redis_memory_limit_mb", "redis_evictions_per_second", "db_connections",
                "heap_used_percent", "service_up")) {
            calls.add(new Call("query_metric", Map.of("name", metric)));
        }
        if (useKnowledge) {
            String summary = alert.annotations().getOrDefault("summary", alert.labels().toString());
            calls.add(new Call("search_knowledge", Map.of("query", summary)));
        }
        return calls;
    }
}
