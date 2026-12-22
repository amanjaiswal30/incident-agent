package dev.incidentagent.demo.worker;

import java.sql.Timestamp;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class OrderStore {

    private final JdbcClient jdbc;

    OrderStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long previousOrders(String customerId) {
        return jdbc.sql("SELECT count(*) FROM order_history WHERE customer_id = :id").param("id", customerId)
                .query(Long.class).single();
    }

    /**
     * Safe to repeat for the same order, because Kafka can deliver a record twice. A second order
     * that reuses a payment reference still fails.
     */
    void save(Order order) {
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
