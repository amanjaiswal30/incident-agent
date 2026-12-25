package dev.incidentagent.tools.telemetry;

import dev.incidentagent.tools.telemetry.data.Snapshot;
import org.springframework.stereotype.Component;

/** Points the tools at the live system, or at one recorded case during an evaluation. */
@Component
public class TelemetrySwitch {

    private final LiveTelemetry live;
    private volatile Telemetry current;

    public TelemetrySwitch(LiveTelemetry live) {
        this.live = live;
        this.current = live;
    }

    public Telemetry current() {
        return current;
    }

    public LiveTelemetry live() {
        return live;
    }

    public boolean isLive() {
        return current == live;
    }

    public void use(Snapshot snapshot) {
        current = new SnapshotTelemetry(snapshot);
    }

    public void useLive() {
        current = live;
    }
}
