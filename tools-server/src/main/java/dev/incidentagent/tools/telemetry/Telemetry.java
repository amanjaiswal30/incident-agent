package dev.incidentagent.tools.telemetry;

import dev.incidentagent.tools.config.Metric;
import dev.incidentagent.tools.telemetry.data.Change;
import dev.incidentagent.tools.telemetry.data.ConsumerGroup;
import dev.incidentagent.tools.telemetry.data.DatabaseState;
import dev.incidentagent.tools.telemetry.data.LogLine;
import dev.incidentagent.tools.telemetry.data.MetricSeries;
import dev.incidentagent.tools.telemetry.data.TopicRecord;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Where the tools get their data. The live system and a recorded case implement the same interface, and
 * all filtering and formatting happens above it, so the agent can't tell which one it is using.
 */
public interface Telemetry {

    /** The moment "now" means for this source. */
    Instant now();

    List<LogLine> logs(Instant since);

    ConsumerGroup consumerGroup();

    List<MetricSeries> metric(Metric metric, Instant since);

    Optional<TopicRecord> record(String topic, int partition, long offset);

    List<Change> changes();

    DatabaseState database();

    /** Empty if this source can't tell. */
    Optional<Boolean> firing(String alert);

}
