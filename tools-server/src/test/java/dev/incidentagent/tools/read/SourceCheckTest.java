package dev.incidentagent.tools.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.incidentagent.tools.telemetry.LiveTelemetry;
import dev.incidentagent.tools.telemetry.TelemetrySwitch;
import dev.incidentagent.tools.telemetry.data.Snapshot;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SourceCheckTest {

    private final TelemetrySwitch telemetry = new TelemetrySwitch(mock(LiveTelemetry.class));

    @Test
    void aHangingSourceDelaysNobodyAndIsNotAskedTwice() {
        var release = new CountDownLatch(1);
        var asked = new AtomicInteger();
        Map<String, SourceProbe> probes = new LinkedHashMap<>();
        probes.put("Kafka", () -> {
            asked.incrementAndGet();
            release.await();
        });
        probes.put("Logs", () -> { });
        probes.put("Prometheus", () -> {
            throw new IllegalStateException("refused\nby host");
        });
        var check = new SourceCheck(telemetry, probes, Duration.ofSeconds(1));

        check.checkSources();
        assertThat(check.checkSources()).isEqualTo("Kafka: down, no answer within 1 seconds\nLogs: ok\nPrometheus: down, refused by host");
        assertThat(asked).hasValue(1);

        release.countDown();
        assertThat(check.checkSources()).contains("Logs: ok");
    }

    @Test
    void aRecordedCaseNeedsNoLiveSource() {
        telemetry.use(new Snapshot(java.time.Instant.now(), List.of(), null, Map.of(), List.of(), List.of(), null));

        assertThat(new SourceCheck(telemetry, Map.of(), Duration.ofSeconds(1)).checkSources()).startsWith("recorded case");
    }
}
