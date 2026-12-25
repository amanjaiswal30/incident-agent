package dev.incidentagent.demo.worker.consumer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Remembers which record each partition is stuck on, and which of those an operator chose to skip. */
@Component
public class FailedRecords {

    private final Map<Integer, Long> failing = new ConcurrentHashMap<>();
    private final Map<Integer, Long> toSkip = new ConcurrentHashMap<>();

    void failed(int partition, long offset) {
        failing.put(partition, offset);
    }

    void succeeded(int partition) {
        failing.remove(partition);
    }

    /** Only a record that is failing right now can be skipped. */
    public boolean requestSkip(int partition, long offset) {
        if (!Long.valueOf(offset).equals(failing.get(partition))) return false;
        toSkip.put(partition, offset);
        return true;
    }

    boolean takeSkip(int partition, long offset) {
        return toSkip.remove(partition, offset);
    }
}
