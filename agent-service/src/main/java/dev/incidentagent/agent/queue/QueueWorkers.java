package dev.incidentagent.agent.queue;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.config.QueueSettings;
import dev.incidentagent.agent.followup.FollowUps;
import dev.incidentagent.agent.source.SourceWatch;
import dev.incidentagent.agent.store.InvestigationStore;
import dev.incidentagent.agent.store.JobQueue;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Everything that runs in the background. The workers take investigations from the queue and hand them to
 * {@link JobRunner}. The timer does the regular jobs, such as renewing the lease.
 *
 * <p>The queue is a database table, so a restart loses nothing and several copies of this service can share the work.
 * A copy owns a run as long as it renews its lease.
 */
@Component
class QueueWorkers {

    private static final Logger log = LoggerFactory.getLogger(QueueWorkers.class);

    private final JobQueue queue;
    private final JobRunner runner;
    private final PermissionRequests permissions;
    private final FollowUps followUps;
    private final SourceWatch sources;
    private final InvestigationStore store;
    private final AgentProperties properties;
    private final QueueSettings settings;
    /** The name of this copy of the service, stored with every run it owns. */
    private final String self = "agent-" + UUID.randomUUID();
    private final ExecutorService workers;
    /** One thread per task, so a slow gateway can't delay the lease. */
    private final ScheduledExecutorService timer = Executors.newScheduledThreadPool(5);
    private volatile boolean stopping;

    QueueWorkers(JobQueue queue, JobRunner runner, PermissionRequests permissions, FollowUps followUps, SourceWatch sources,
            InvestigationStore store, AgentProperties properties) {
        this.queue = queue;
        this.runner = runner;
        this.permissions = permissions;
        this.followUps = followUps;
        this.sources = sources;
        this.store = store;
        this.properties = properties;
        this.settings = properties.queue();
        this.workers = Executors.newFixedThreadPool(settings.workers());
    }

    @EventListener(ApplicationReadyEvent.class)
    void begin() {
        for (int i = 0; i < settings.workers(); i++) workers.submit(this::work);
        repeat("lease renewal", settings.lease().dividedBy(4), this::renewLease);
        repeat("permission check", properties.permission().poll(), permissions::check);
        repeat("follow-up", properties.followUp().poll(), followUps::check);
        repeat("source check", properties.sourceChecks().every(), sources::check);
        repeat("cleanup", Duration.ofHours(1), this::deleteOld);
    }

    /** One worker thread: take the next investigation, run it to its end, repeat. */
    private void work() {
        while (!stopping) {
            try {
                var job = queue.claim(self, settings.lease());
                if (job.isPresent()) runner.handle(job.get(), self);
                else Thread.sleep(settings.poll().toMillis());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.error("The queue can't be read. Trying again in 5 seconds", e);
                try {
                    Thread.sleep(5_000);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    private void renewLease() {
        queue.renew(self, settings.lease());
        int recovered = queue.recover(settings.maxAttempts());
        if (recovered > 0) log.warn("{} investigations lost their worker and were queued again or ended", recovered);
    }

    private void deleteOld() {
        if (!properties.retention().isZero()) store.deleteOlderThan(properties.retention());
    }

    private void repeat(String name, Duration every, Runnable task) {
        timer.scheduleWithFixedDelay(() -> {
            try {
                task.run();
            } catch (RuntimeException e) { // An exception would cancel every later run.
                log.error("The {} failed and will be tried again", name, e);
            }
        }, 0, every.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Lets running investigations finish for a while, then hands the rest to the next copy. */
    @PreDestroy
    void stop() throws InterruptedException {
        stopping = true;
        runner.stopping();
        workers.shutdown();
        if (!workers.awaitTermination(settings.shutdownWait().toMillis(), TimeUnit.MILLISECONDS)) {
            workers.shutdownNow();
            workers.awaitTermination(2, TimeUnit.SECONDS);
        }
        timer.shutdownNow();
        int released = queue.release(self);
        if (released > 0) log.info("{} unfinished investigations went back to the queue", released);
    }
}
