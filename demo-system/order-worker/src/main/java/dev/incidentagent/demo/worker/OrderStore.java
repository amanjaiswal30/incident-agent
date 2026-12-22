package dev.incidentagent.demo.worker;

import java.sql.Timestamp;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class OrderStore {

    private static final Duration CACHE_TTL = Duration.ofMinutes(10);

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;

    OrderStore(JdbcClient jdbc, StringRedisTemplate redis) {
        this.jdbc = jdbc;
        this.redis = redis;
    }

    /** Safe to repeat: Kafka can deliver the same record twice. */
    void save(Order order) {
        jdbc.sql("""
                INSERT INTO orders (order_id, customer_id, amount, placed_at)
                VALUES (:orderId, :customerId, :amount, :placedAt)
                ON CONFLICT (order_id) DO NOTHING
                """)
                .param("orderId", order.orderId())
                .param("customerId", order.customerId())
                .param("amount", order.amount())
                .param("placedAt", Timestamp.from(order.placedAt()))
                .update();
        redis.opsForValue().set("latest-order:" + order.customerId(), order.orderId().toString(), CACHE_TTL);
    }
}
