package dev.incidentagent.agent.queue;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Prompts;
import dev.incidentagent.agent.investigation.Strategy;
import dev.incidentagent.agent.store.InvestigationOptions;
import dev.incidentagent.agent.store.JobQueue;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Where an investigation begins: the web layer calls {@link #start} for every alert. It only puts a row into the
 * queue, so the caller gets an answer at once. {@link QueueWorkers} does the rest.
 */
@Service
public class InvestigationService {

    private final JobQueue queue;
    private final AgentProperties properties;
    private final String version;

    public InvestigationService(JobQueue queue, AgentProperties properties, MeterRegistry metrics) {
        this.queue = queue;
        this.properties = properties;
        this.version = Prompts.version(properties);
        Gauge.builder("investigation.waiting", queue, JobQueue::waiting).register(metrics);
    }

    /**
     * Puts an investigation in the queue.
     *
     * @param alertKey the same for every repetition of one alert
     * @return empty if this alert is being investigated or was a moment ago
     * @throws QueueFullException if too much is waiting already
     */
    public Optional<UUID> start(Alert alert, String alertKey, Strategy strategy, InvestigationOptions options) {
        int waiting = queue.waiting();
        if (waiting >= properties.queue().maxWaiting()) throw new QueueFullException(waiting);
        var id = UUID.randomUUID();
        boolean added = queue.enqueue(id, alert, alertKey, strategy, properties.model().name(),
                version + options.versionSuffix(), options,
                properties.repeatAfter());
        return added ? Optional.of(id) : Optional.empty();
    }
}
