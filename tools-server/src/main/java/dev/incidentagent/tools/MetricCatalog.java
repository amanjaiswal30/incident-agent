package dev.incidentagent.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** A fixed list of metrics. The agent picks a name, so it can't send an arbitrary or malformed query. */
final class MetricCatalog {

    record Metric(String name, String description, String query) {
    }

    private static final String WORKER = "{job=\"order-worker\"}";
    private static final String API_ORDERS = "{job=\"order-api\",uri=\"/orders\"}";

    private static final Map<String, Metric> METRICS = List.of(
            new Metric("consumer_lag", "Records waiting, per partition",
                    "sum by (partition) (kafka_consumergroup_lag{consumergroup=\"order-worker\",topic=\"orders\"})"),
            new Metric("committed_offset", "Committed offset per partition; a flat line means no progress",
                    "sum by (partition) (kafka_consumergroup_current_offset"
                            + "{consumergroup=\"order-worker\",topic=\"orders\"})"),
            new Metric("records_produced_per_second", "Records written to the orders topic, per partition",
                    "sum by (partition) (rate(kafka_topic_partition_current_offset{topic=\"orders\"}[30s]))"),
            new Metric("consumer_rebalances", "Rebalances since order-worker started",
                    "sum(kafka_consumer_coordinator_rebalance_total" + WORKER + ")"),
            new Metric("orders_processed_per_second", "order-worker attempts by outcome",
                    "sum by (outcome) (rate(order_processing_seconds_count" + WORKER + "[30s]))"),
            new Metric("order_processing_ms", "Average time order-worker spends on one order",
                    "1000 * sum(rate(order_processing_seconds_sum" + WORKER + "[30s]))"
                            + " / sum(rate(order_processing_seconds_count" + WORKER + "[30s]))"),
            new Metric("api_requests_per_second", "Requests completed by order-api, by HTTP status",
                    "sum by (status) (rate(http_server_requests_seconds_count" + API_ORDERS + "[30s]))"),
            new Metric("api_latency_ms", "Average order-api handling time; excludes time spent queueing for a thread",
                    "1000 * sum(rate(http_server_requests_seconds_sum" + API_ORDERS + "[30s]))"
                            + " / sum(rate(http_server_requests_seconds_count" + API_ORDERS + "[30s]))"),
            new Metric("api_threads_busy", "order-api request threads in use",
                    "sum(tomcat_threads_busy_threads{job=\"order-api\"})"),
            new Metric("api_threads_max", "order-api request thread limit",
                    "sum(tomcat_threads_config_max_threads{job=\"order-api\"})"),
            new Metric("payment_calls_per_second", "Calls from order-api to payments, by outcome",
                    "sum by (outcome) (rate(payment_calls_seconds_count[30s]))"),
            new Metric("payment_latency_ms", "Average time of a call to payments",
                    "1000 * sum(rate(payment_calls_seconds_sum[30s])) / sum(rate(payment_calls_seconds_count[30s]))"),
            new Metric("cache_lookups_per_second", "Customer profile lookups in Redis, by hit or miss",
                    "sum by (result) (rate(customer_cache_lookups_total[30s]))"),
            new Metric("redis_up", "1 when Redis answers", "redis_up"),
            new Metric("redis_memory_mb", "Memory used by Redis", "redis_memory_used_bytes / 1048576"),
            new Metric("redis_memory_limit_mb", "Redis memory limit; 0 means no limit",
                    "redis_memory_max_bytes / 1048576"),
            new Metric("redis_evictions_per_second", "Keys Redis removed to stay under its memory limit",
                    "rate(redis_evicted_keys_total[30s])"),
            new Metric("db_connections", "order-worker connection pool: active, waiting for one, and the maximum",
                    "label_replace(hikaricp_connections_active" + WORKER + ", \"kind\", \"active\", \"\", \"\")"
                            + " or label_replace(hikaricp_connections_pending" + WORKER
                            + ", \"kind\", \"waiting\", \"\", \"\")"
                            + " or label_replace(hikaricp_connections_max" + WORKER
                            + ", \"kind\", \"max\", \"\", \"\")"),
            new Metric("heap_used_percent", "Java heap in use, by service",
                    "100 * sum by (job) (jvm_memory_used_bytes{area=\"heap\"})"
                            + " / sum by (job) (jvm_memory_max_bytes{area=\"heap\"} > 0)"),
            new Metric("gc_time_percent", "Share of time spent in garbage collection, by service",
                    "100 * sum by (job) (rate(jvm_gc_pause_seconds_sum[30s]))"),
            new Metric("service_up", "1 when the service answers its metrics endpoint",
                    "up{job=~\"order-api|order-worker|payments\"}"))
            .stream().collect(Collectors.toMap(Metric::name, metric -> metric, (a, b) -> a, LinkedHashMap::new));

    private MetricCatalog() {
    }

    static Metric find(String name) {
        return METRICS.get(name);
    }

    static Iterable<Metric> all() {
        return METRICS.values();
    }

    static String describe() {
        return METRICS.values().stream().map(m -> m.name() + ": " + m.description())
                .collect(Collectors.joining("\n"));
    }
}
