package dev.incidentagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.incidentagent.tools.KnowledgeBase.Chunk;
import dev.incidentagent.tools.Telemetry.ConsumerGroup;
import dev.incidentagent.tools.Telemetry.Database;
import dev.incidentagent.tools.Telemetry.LogLine;
import dev.incidentagent.tools.Telemetry.PartitionState;
import dev.incidentagent.tools.Telemetry.Point;
import dev.incidentagent.tools.Telemetry.Series;
import dev.incidentagent.tools.Telemetry.Snapshot;
import dev.incidentagent.tools.Telemetry.TopicRecord;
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
            Map.of("committed_offset", List.of(new Series(Map.of("partition", "1"),
                    List.of(new Point(NOW.minusSeconds(45), 98), new Point(NOW, 98))))),
            List.of(new TopicRecord("orders", 1, 98, NOW, "customer-1", "{broken")),
            List.of(), new Database(List.of(), List.of(), List.of()));
    private final TelemetrySwitch telemetry = new TelemetrySwitch(mock(LiveTelemetry.class));
    private final ReadTools tools = new ReadTools(telemetry, mock(KnowledgeBase.class));

    ReadToolsTest() {
        telemetry.use(snapshot);
    }

    @Test
    void groupsRepeatedLogLines() {
        assertThat(tools.searchLogs(null, "error", null, null))
                .contains("1 distinct lines", "partition=1 offset=98 Cannot parse [repeated 2 times since 10:09:30]");
    }

    @Test
    void saysWhenNothingMatches() {
        assertThat(tools.searchLogs("payments", "", "null", 5)).startsWith("No matching log lines");
        assertThat(tools.queryMetric("consumer_lag", null)).startsWith("No data");
        assertThat(tools.peekRecord(0, 5)).startsWith("No record available");
    }

    @Test
    void anUnknownMetricListsTheValidOnes() {
        assertThat(tools.queryMetric("lag", null)).contains("Unknown metric 'lag'", "consumer_lag:");
    }

    @Test
    void showsAPartitionThatIsNotMoving() {
        assertThat(tools.getConsumerGroup()).contains("partition=1 committed=98 end=160 lag=62 owner=c-1 moved_last_minute=0");
    }

    @Test
    void aSnapshotSurvivesJson() {
        var json = JsonMapper.builder().build();
        assertThat(json.readValue(json.writeValueAsString(snapshot), Snapshot.class)).isEqualTo(snapshot);
    }

    @Test
    void mergesRankingsByPosition() {
        Chunk a = chunk("a"), b = chunk("b"), c = chunk("c");
        assertThat(KnowledgeBase.merge(List.of(List.of(a, b), List.of(b, c)), 2)).containsExactly(b, a);
    }

    @Test
    void splitsRunbooksIntoSections() {
        assertThat(KnowledgeBase.split("kafka.md", "# Kafka\n\nintro\n\n## One\n\nfirst\n\n## Two\n\nsecond\n"))
                .extracting(Chunk::title).containsExactly("One", "Two");
    }

    private static Chunk chunk(String id) {
        return new Chunk(id, "s", id, id);
    }

    private static LogLine line(int seconds, String level, String message) {
        return new LogLine(NOW.plusSeconds(seconds), "order-worker", level, message, 1, 98L);
    }
}
