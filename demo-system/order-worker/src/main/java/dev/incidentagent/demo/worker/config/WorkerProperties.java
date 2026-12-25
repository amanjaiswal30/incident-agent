package dev.incidentagent.demo.worker.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings that faults change. The defaults are healthy.
 *
 * @param topic              topic to consume
 * @param release            release identifier; 1.5.0 contains a bug
 * @param handlingTime       normal work per order
 * @param fraudCheckTime     extra time per order spent on a fraud check
 * @param profileCacheTtl    how long customer profiles stay in Redis
 * @param auditTrailEnabled  writes an audit entry per order; leaks a database connection each time
 * @param keepOrderHistory   keeps processed orders in memory; nothing ever removes them
 */
@ConfigurationProperties("app")
public record WorkerProperties(String topic, String release, Duration handlingTime, Duration fraudCheckTime,
        Duration profileCacheTtl, boolean auditTrailEnabled, boolean keepOrderHistory) {
}
