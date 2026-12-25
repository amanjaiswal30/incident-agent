package dev.incidentagent.demo.worker.storage;

import dev.incidentagent.demo.worker.order.Order;
import java.sql.Timestamp;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Saves orders in Postgres. */
@Component
public class OrderStore {

    private final JdbcClient jdbc;

    public OrderStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long previousOrders(String customerId) {
        return jdbc.sql("SELECT count(*) FROM order_history WHERE customer_id = :id").param("id", customerId)
                .query(Long.class).single();
    }

    /**
     * Safe to repeat for the same order, because Kafka can deliver a record twice. A second order
     * that reuses a payment reference still fails.
     */
    public void save(Order order) {
        jdbc.sql("""
                INSERT INTO orders (order_id, customer_id, amount, payment_ref, placed_at)
                VALUES (:orderId, :customerId, :amount, :paymentRef, :placedAt)
                ON CONFLICT (order_id) DO NOTHING
                """)
                .param("orderId", order.orderId())
                .param("customerId", order.customerId())
                .param("amount", order.amount())
                .param("paymentRef", order.paymentRef())
                .param("placedAt", Timestamp.from(order.placedAt()))
                .update();
    }
}
