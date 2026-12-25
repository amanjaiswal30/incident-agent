package dev.incidentagent.demo.worker.storage;

import dev.incidentagent.demo.worker.config.WorkerProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Customer profiles are slow to build in Postgres, so they are cached in Redis. */
@Component
public class CustomerProfiles {

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;
    private final WorkerProperties properties;
    private final MeterRegistry metrics;

    public CustomerProfiles(JdbcClient jdbc, StringRedisTemplate redis, WorkerProperties properties, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.properties = properties;
        this.metrics = metrics;
    }

    public String find(String customerId) {
        String key = "profile:" + customerId;
        String cached = redis.opsForValue().get(key);
        metrics.counter("customer.cache.lookups", "result", cached == null ? "miss" : "hit").increment();
        if (cached != null) return cached;
        String profile = jdbc.sql("SELECT build_customer_profile(:id)").param("id", customerId)
                .query(String.class).single();
        redis.opsForValue().set(key, profile, properties.profileCacheTtl());
        return profile;
    }
}
