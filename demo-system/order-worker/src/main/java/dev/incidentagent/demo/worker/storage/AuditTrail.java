package dev.incidentagent.demo.worker.storage;

import dev.incidentagent.demo.worker.order.Order;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.stereotype.Component;

/** Writes one line per order into the history table. */
@Component
public class AuditTrail {

    private final DataSource dataSource;

    public AuditTrail(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** DELIBERATE BUG: the connection is never closed, so each call takes one from the pool for good. */
    @SuppressWarnings("resource")
    public void record(Order order) {
        try {
            var connection = dataSource.getConnection();
            connection.createStatement().execute("SELECT 1");
        } catch (SQLException e) {
            throw new IllegalStateException("Audit entry failed: " + e.getMessage(), e);
        }
    }
}
