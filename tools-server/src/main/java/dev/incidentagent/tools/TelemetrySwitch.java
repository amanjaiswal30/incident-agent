package dev.incidentagent.tools;

import org.springframework.stereotype.Component;

/** Points the tools at the live system, or at one recorded case during an evaluation. */
@Component
class TelemetrySwitch {

    private final LiveTelemetry live;
    private volatile Telemetry current;

    TelemetrySwitch(LiveTelemetry live) {
        this.live = live;
        this.current = live;
    }

    Telemetry current() {
        return current;
    }

    LiveTelemetry live() {
        return live;
    }

    boolean isLive() {
        return current == live;
    }

    void use(Telemetry.Snapshot snapshot) {
        current = new SnapshotTelemetry(snapshot);
    }

    void useLive() {
        current = live;
    }
}
