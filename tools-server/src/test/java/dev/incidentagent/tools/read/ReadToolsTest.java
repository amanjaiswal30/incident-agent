package dev.incidentagent.tools.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.incidentagent.tools.action.Pager;
import dev.incidentagent.tools.config.TestConfig;
import dev.incidentagent.tools.config.ToolsProperties;
import dev.incidentagent.tools.knowledge.KnowledgeBase;
import dev.incidentagent.tools.knowledge.KnowledgeChunk;
import dev.incidentagent.tools.telemetry.LiveTelemetry;
import dev.incidentagent.tools.telemetry.MetricCatalog;
import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import dev.incidentagent.tools.telemetry.data.ConsumerGroup;
import dev.incidentagent.tools.telemetry.data.DatabaseSession;
import dev.incidentagent.tools.telemetry.data.DatabaseState;
import dev.incidentagent.tools.telemetry.data.LogLine;
import dev.incidentagent.tools.telemetry.data.MetricPoint;
import dev.incidentagent.tools.telemetry.data.MetricSeries;
import dev.incidentagent.tools.telemetry.data.PartitionState;
import dev.incidentagent.tools.telemetry.data.Snapshot;
import dev.incidentagent.tools.telemetry.data.TopicRecord;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ReadToolsTest {

    private static final Instant NOW = Instant.parse("2027-01-01T10:10:00Z");

    private final Snapshot snapshot = new Snapshot(NOW,
            List.of(line(-900, "INFO", "too old"), line(-30, "ERROR", "Cannot parse"), line(-20, "ERROR", "Cannot parse"),
                    line(-10, "INFO", "fine")),
            new ConsumerGroup("order-worker", "Stable", List.of(new PartitionState("orders", 1, 98L, 160, "c-1"))),
            Map.of("committed_offset", List.of(new MetricSeries(Map.of("partition", "1"),
                    List.of(new MetricPoint(NOW.minusSeconds(45), 98), new MetricPoint(NOW, 98))))),
            List.of(new TopicRecord("orders", 1, 98, NOW, "customer-1", "{broken")),
            List.of(), new DatabaseState(List.of(), List.of(), List.of()));
    private final TelemetrySwitch telemetry = new TelemetrySwitch(mock(LiveTelemetry.class));
    private final ToolsProperties properties = TestConfig.properties(Path.of("unused"));
    private final MetricCatalog catalog = new MetricCatalog(properties);
    private final LogTools logs = new LogTools(telemetry, properties);
    private final KafkaTools kafka = new KafkaTools(telemetry, catalog, properties);
    private final MetricQuery metrics = new MetricQuery(telemetry, catalog, properties);
    private final DatabaseTools database = new DatabaseTools(telemetry);

    ReadToolsTest() {
        telemetry.use(snapshot);
    }

    @Test
    void groupsRepeatedLogLines() {
        assertThat(logs.searchLogs(null, "error", null, null))
                .contains("1 kinds of line", "partition=1 offset=98 Cannot parse [repeated 2 times since 10:09:30]");
    }

    @Test
    void groupsLinesThatDifferOnlyInNumbersButNotAcrossPartitions() {
        telemetry.use(with(List.of(
                new LogLine(NOW.minusSeconds(30), "order-worker", "ERROR", "Bad order 7", 1, 97L),
                new LogLine(NOW.minusSeconds(20), "order-worker", "ERROR", "Bad order 8", 1, 98L),
                new LogLine(NOW.minusSeconds(10), "order-worker", "ERROR", "Bad order 9", 2, 5L)), List.of()));

        assertThat(logs.searchLogs(null, null, null, null)).contains("2 kinds of line", "partition=2 offset=5 Bad order 9\n",
                "partition=1 offset=98 Bad order 8 [with other numbers or IDs, 2 times since 10:09:30, at 2 different offsets]");
    }

    @Test
    void foldsIdenticalIdleSessionsButNeverABlockedOne() {
        telemetry.use(with(List.of(), List.of(session(1, "idle", 5, ""), session(2, "idle", 9, ""),
                session(3, "active", 40, "7"), session(4, "idle in transaction", 60, ""))));

        assertThat(database.inspectDatabase()).contains("sessions=2 user=worker app=jdbc state=idle", "seconds=9",
                "pid=3 user=worker app=jdbc state=active", "blocked_by=7", "pid=4").doesNotContain("pid=1 ", "pid=2 ");
    }

    @Test
    void logTextCannotNotifyAWholeSlackChannel() {
        assertThat(Pager.slackText("<!channel> a & b")).isEqualTo("&lt;!channel&gt; a &amp; b");
    }

    @Test
    void aSourceThatDoesNotAnswerIsNotTheSameAsNothingFound() {
        var broken = mock(LiveTelemetry.class);
        when(broken.now()).thenReturn(NOW);
        when(broken.logs(any())).thenThrow(new IllegalStateException("The log folder is missing"));
        when(broken.metric(any(), any())).thenThrow(new IllegalStateException("refused"));
        when(broken.database()).thenThrow(new IllegalStateException("refused"));
        when(broken.consumerGroup()).thenReturn(snapshot.consumerGroup());
        var source = new TelemetrySwitch(broken);

        assertThat(new LogTools(source, properties).searchLogs(null, null, null, null)).startsWith("UNAVAILABLE: The log source did not answer. The log folder is missing");
        assertThat(new MetricQuery(source, catalog, properties).query("redis_up", null)).startsWith("UNAVAILABLE: Prometheus");
        assertThat(new DatabaseTools(source).inspectDatabase()).startsWith("UNAVAILABLE: Postgres");
        // Kafka still answers, so only the column that comes from Prometheus is missing.
        assertThat(new KafkaTools(source, catalog, properties).getConsumerGroup()).contains("lag=62", "moved_last_minute=unknown");
    }

    @Test
    void noLinesAtAllIsReportedAsSuspicious() {
        telemetry.use(with(List.of(), List.of()));

        assertThat(logs.searchLogs(null, "ERROR", null, null)).contains("no lines at all", "does not show that there were no errors");
    }

    @Test
    void aRecordingCannotTellWhetherAnAlertIsFiring() {
        assertThat(new AlertTools(telemetry).checkAlert("ConsumerLagHigh")).isEqualTo("alert=ConsumerLagHigh state=unknown");
    }

    @Test
    void saysWhenNothingMatches() {
        assertThat(logs.searchLogs("payments", "", "null", 5)).startsWith("No matching log lines");
        assertThat(metrics.query("consumer_lag", null)).startsWith("No data");
        assertThat(kafka.peekRecord(0, 5)).startsWith("No record available");
    }

    @Test
    void anUnknownMetricListsTheValidOnes() {
        assertThat(metrics.query("lag", null)).contains("Unknown metric 'lag'", "consumer_lag:");
    }

    @Test
    void showsAPartitionThatIsNotMoving() {
        assertThat(kafka.getConsumerGroup()).contains("partition=1 committed=98 end=160 lag=62 owner=c-1 moved_last_minute=0");
    }

    @Test
    void aSnapshotSurvivesJson() {
        var json = JsonMapper.builder().build();
        assertThat(json.readValue(json.writeValueAsString(snapshot), Snapshot.class)).isEqualTo(snapshot);
    }

    @Test
    void mergesRankingsByPosition() {
        KnowledgeChunk a = chunk("a"), b = chunk("b"), c = chunk("c");
        assertThat(KnowledgeBase.merge(List.of(List.of(a, b), List.of(b, c)), 2)).containsExactly(b, a);
    }

    @Test
    void splitsRunbooksIntoSections() {
        assertThat(KnowledgeBase.split("kafka.md", "# Kafka\n\nintro\n\n## One\n\nfirst\n\n## Two\n\nsecond\n"))
                .extracting(KnowledgeChunk::title).containsExactly("One", "Two");
    }

    private Snapshot with(List<LogLine> logs, List<DatabaseSession> sessions) {
        return new Snapshot(NOW, logs, snapshot.consumerGroup(), Map.of(), List.of(), List.of(),
                new DatabaseState(sessions, List.of(), List.of()));
    }

    private static DatabaseSession session(int pid, String state, long seconds, String blockedBy) {
        return new DatabaseSession(pid, "jdbc", "worker", state, "none", seconds, blockedBy, "SELECT 1");
    }

    private static KnowledgeChunk chunk(String id) {
        return new KnowledgeChunk(id, "s", id, id);
    }

    private static LogLine line(int seconds, String level, String message) {
        return new LogLine(NOW.plusSeconds(seconds), "order-worker", level, message, 1, 98L);
    }
}
