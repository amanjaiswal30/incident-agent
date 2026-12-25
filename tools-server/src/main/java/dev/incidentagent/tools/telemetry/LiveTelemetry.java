package dev.incidentagent.tools.telemetry;

import dev.incidentagent.tools.change.ChangeLog;
import dev.incidentagent.tools.config.Metric;
import dev.incidentagent.tools.config.ToolsProperties;
import dev.incidentagent.tools.telemetry.data.Change;
import dev.incidentagent.tools.telemetry.data.ConsumerGroup;
import dev.incidentagent.tools.telemetry.data.DatabaseSession;
import dev.incidentagent.tools.telemetry.data.DatabaseState;
import dev.incidentagent.tools.telemetry.data.LogLine;
import dev.incidentagent.tools.telemetry.data.MetricPoint;
import dev.incidentagent.tools.telemetry.data.MetricSeries;
import dev.incidentagent.tools.telemetry.data.PartitionState;
import dev.incidentagent.tools.telemetry.data.TableUse;
import dev.incidentagent.tools.telemetry.data.TopicRecord;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the running system: log files, Kafka, Prometheus, Postgres and the change log. */
@Component
public class LiveTelemetry implements Telemetry {

    private final ToolsProperties properties;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ChangeLog changeLog;
    private final HttpClient http = HttpClient.newHttpClient();
    private Admin admin;

    public LiveTelemetry(ToolsProperties properties, JdbcClient jdbc, JsonMapper json, ChangeLog changeLog) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.json = json;
        this.changeLog = changeLog;
    }

    @Override
    public Instant now() {
        return Instant.now();
    }

    @Override
    public List<LogLine> logs(Instant since) {
        Path dir = properties.runtimeDir().resolve("logs");
        if (!Files.isDirectory(dir)) throw new IllegalStateException("The log folder is missing");
        var lines = new ArrayList<LogLine>();
        try (var files = Files.newDirectoryStream(dir, "*.jsonl")) {
            for (Path file : files) {
                for (String line : tail(file).split("\n")) {
                    parse(line).filter(entry -> !entry.time().isBefore(since)).ifPresent(lines::add);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        lines.sort(Comparator.comparing(LogLine::time));
        return lines;
    }

    public void checkLogs() throws IOException {
        Path dir = properties.runtimeDir().resolve("logs");
        if (!Files.isDirectory(dir)) throw new IllegalStateException("The log folder is missing");
        Files.newDirectoryStream(dir, "*.jsonl").close();
    }

    public void checkPrometheus() throws IOException, InterruptedException {
        try {
            askPrometheus(properties.prometheus().url() + "/api/v1/query?query=1");
        } catch (IOException e) {
            throw new IOException("It can't be reached" + (e.getMessage() == null ? "" : ": " + e.getMessage()), e);
        }
    }

    public void checkDatabase() {
        jdbc.sql("SELECT 1").query(Integer.class).single();
    }

    private String tail(Path file) throws IOException {
        try (var in = new RandomAccessFile(file.toFile(), "r")) {
            long start = Math.max(0, in.length() - properties.logs().tailBytes());
            in.seek(start);
            var bytes = new byte[(int) (in.length() - start)];
            in.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private Optional<LogLine> parse(String line) {
        try {
            var node = json.readTree(line);
            if (!node.hasNonNull("@timestamp") || !node.hasNonNull("message")) return Optional.empty();
            return Optional.of(new LogLine(
                    OffsetDateTime.parse(node.get("@timestamp").asString()).toInstant(),
                    node.path("service").asString("unknown"),
                    node.path("level").asString("INFO"),
                    node.get("message").asString(),
                    node.hasNonNull("partition") ? Integer.valueOf(node.get("partition").asString()) : null,
                    node.hasNonNull("offset") ? Long.valueOf(node.get("offset").asString()) : null));
        } catch (JacksonException | java.time.DateTimeException | NumberFormatException e) {
            return Optional.empty(); // The first line of a tail is often cut in half.
        }
    }

    @Override
    public ConsumerGroup consumerGroup() {
        String name = properties.kafka().group();
        String topic = properties.kafka().topic();
        long millis = properties.kafka().timeout().toMillis();
        try {
            int count = admin().describeTopics(List.of(topic)).allTopicNames().get(millis, TimeUnit.MILLISECONDS)
                    .get(topic).partitions().size();
            var ends = new HashMap<TopicPartition, OffsetSpec>();
            for (int p = 0; p < count; p++) ends.put(new TopicPartition(topic, p), OffsetSpec.latest());
            var committed = admin().listConsumerGroupOffsets(name).partitionsToOffsetAndMetadata()
                    .get(millis, TimeUnit.MILLISECONDS);
            var latest = admin().listOffsets(ends).all().get(millis, TimeUnit.MILLISECONDS);
            var group = admin().describeConsumerGroups(List.of(name)).describedGroups().get(name)
                    .get(millis, TimeUnit.MILLISECONDS);
            var owners = new HashMap<TopicPartition, String>();
            group.members().forEach(member -> member.assignment().topicPartitions()
                    .forEach(partition -> owners.put(partition, member.clientId())));
            var partitions = new ArrayList<PartitionState>();
            for (int p = 0; p < count; p++) {
                var partition = new TopicPartition(topic, p);
                var offset = committed.get(partition);
                partitions.add(new PartitionState(topic, p, offset == null ? null : offset.offset(),
                        latest.get(partition).offset(), owners.get(partition)));
            }
            return new ConsumerGroup(name, group.groupState().toString(), partitions);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Kafka did not answer: " + e.getMessage(), e);
        }
    }

    @PreDestroy
    synchronized void close() {
        if (admin != null) admin.close(Duration.ofSeconds(2));
    }

    private synchronized Admin admin() {
        if (admin == null) {
            admin = Admin.create(Map.of("bootstrap.servers", properties.kafka().bootstrapServers()));
        }
        return admin;
    }

    @Override
    public List<MetricSeries> metric(Metric metric, Instant since) {
        Instant end = now();
        String url = "%s/api/v1/query_range?query=%s&start=%d&end=%d&step=%d".formatted(
                properties.prometheus().url(), URLEncoder.encode(metric.query(), StandardCharsets.UTF_8),
                since.getEpochSecond(), end.getEpochSecond(), Math.max(1, properties.prometheus().step().toSeconds()));
        try {
            var body = askPrometheus(url);
            var result = new ArrayList<MetricSeries>();
            for (JsonNode series : body.at("/data/result")) {
                var labels = new HashMap<String, String>();
                series.get("metric").properties().forEach(label -> {
                    if (!List.of("__name__", "instance", "pool", "application").contains(label.getKey())) {
                        labels.put(label.getKey(), label.getValue().asString());
                    }
                });
                var points = new ArrayList<MetricPoint>();
                for (JsonNode point : series.get("values")) {
                    double value = Double.parseDouble(point.get(1).asString().replace("Inf", "Infinity"));
                    if (Double.isFinite(value)) {
                        points.add(new MetricPoint(Instant.ofEpochSecond(point.get(0).asLong()), value));
                    }
                }
                if (!points.isEmpty()) result.add(new MetricSeries(labels, points));
            }
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException("Prometheus did not answer", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }

    private JsonNode askPrometheus(String url) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(properties.prometheus().timeout()).build();
        var body = json.readTree(http.send(request, BodyHandlers.ofString()).body());
        if (!"success".equals(body.path("status").asString(""))) {
            throw new IllegalStateException("Prometheus rejected the query: " + body.path("error").asString(""));
        }
        return body;
    }

    @Override
    public Optional<Boolean> firing(String alert) {
        try {
            for (JsonNode active : askPrometheus(properties.prometheus().url() + "/api/v1/alerts").at("/data/alerts")) {
                if (alert.equals(active.at("/labels/alertname").asString(""))) return Optional.of(true);
            }
            return Optional.of(false);
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }

    @Override
    public Optional<TopicRecord> record(String topic, int partition, long offset) {
        var config = Map.<String, Object>of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, properties.kafka().bootstrapServers(),
                ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none",
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        // No group ID, so reading here never affects order-worker.
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            var target = new TopicPartition(topic, partition);
            // Asking for a partition that doesn't exist would wait for the time limit and look like an outage.
            if (partition < 0 || partition >= consumer.partitionsFor(topic, Duration.ofSeconds(5)).size()) return Optional.empty();
            long end = consumer.endOffsets(List.of(target), Duration.ofSeconds(5)).getOrDefault(target, 0L);
            if (offset < 0 || offset >= end) return Optional.empty();
            consumer.assign(List.of(target));
            consumer.seek(target, offset);
            for (var found : consumer.poll(Duration.ofSeconds(5)).records(target)) {
                return Optional.of(new TopicRecord(topic, partition, found.offset(),
                        Instant.ofEpochMilli(found.timestamp()), found.key(), found.value()));
            }
            return Optional.empty();
        }
    }

    @Override
    public List<Change> changes() {
        return changeLog.all();
    }

    @Override
    public DatabaseState database() {
        var sessions = jdbc.sql("""
                SELECT pid, coalesce(application_name, '') AS application, usename AS username, coalesce(state, '') AS state,
                       coalesce(wait_event_type || ':' || wait_event, 'nothing') AS waiting_on,
                       coalesce(extract(epoch FROM now() - coalesce(xact_start, query_start)), 0)::bigint AS seconds,
                       array_to_string(pg_blocking_pids(pid), ',') AS blocked_by,
                       left(regexp_replace(query, '\\s+', ' ', 'g'), 160) AS query
                FROM pg_stat_activity
                WHERE datname = current_database() AND usename IS NOT NULL
                  AND usename NOT IN (:hidden) AND coalesce(application_name, '') NOT IN (:hiddenApplications) AND pid <> pg_backend_pid()
                ORDER BY (state = 'idle'), seconds DESC LIMIT :limit
                """).param("hidden", properties.database().hiddenUsers()).param("hiddenApplications", properties.database().hiddenApplications())
                .param("limit", properties.database().maxSessions()).query((row, n) -> new DatabaseSession(row.getInt("pid"), row.getString("application"),
                row.getString("username"), row.getString("state"), row.getString("waiting_on"),
                row.getLong("seconds"), row.getString("blocked_by"), row.getString("query"))).list();
        var tables = jdbc.sql("""
                SELECT relname, seq_scan, seq_tup_read, coalesce(idx_scan, 0) AS idx_scan, n_live_tup
                FROM pg_stat_user_tables WHERE relname IN (:tables) ORDER BY relname
                """).param("tables", properties.database().tables()).query((row, n) -> new TableUse(row.getString(1), row.getLong(2), row.getLong(3),
                row.getLong(4), row.getLong(5))).list();
        // Index definitions need a table lock, so this would hang while someone else holds one. Names do not.
        var indexes = jdbc.sql("""
                SELECT relname || ': ' || indexrelname FROM pg_stat_user_indexes
                WHERE relname IN (:tables) ORDER BY 1
                """).param("tables", properties.database().tables()).query(String.class).list();
        return new DatabaseState(sessions, tables, indexes);
    }
}
