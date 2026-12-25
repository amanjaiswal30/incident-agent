package dev.incidentagent.demo.worker.consumer;

import dev.incidentagent.demo.worker.config.WorkerProperties;
import dev.incidentagent.demo.worker.order.Order;
import dev.incidentagent.demo.worker.storage.AuditTrail;
import dev.incidentagent.demo.worker.storage.CustomerProfiles;
import dev.incidentagent.demo.worker.storage.OrderStore;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;

/** What happens to one order: look up the customer, save the order, and write the audit entry. */
@Component
class OrderProcessor {

    private final CustomerProfiles profiles;
    private final OrderStore store;
    private final AuditTrail audit;
    private final WorkerProperties properties;
    private final List<byte[]> history = new CopyOnWriteArrayList<>();

    OrderProcessor(CustomerProfiles profiles, OrderStore store, AuditTrail audit, WorkerProperties properties) {
        this.profiles = profiles;
        this.store = store;
        this.audit = audit;
        this.properties = properties;
    }

    public void process(Order order) {
        profiles.find(order.customerId());
        store.previousOrders(order.customerId());
        pause(properties.handlingTime());
        pause(properties.fraudCheckTime());
        if ("1.5.0".equals(properties.release())) applyDiscount(null);
        if (properties.auditTrailEnabled()) audit.record(order);
        if (properties.keepOrderHistory()) history.add(new byte[400_000]);
        store.save(order);
    }

    /** Release 1.5.0 calls this without checking that the customer has a discount. */
    private static int applyDiscount(Integer discountPercent) {
        return 100 - discountPercent.intValue();
    }

    private static void pause(Duration time) {
        if (time.isZero()) return;
        try {
            Thread.sleep(time.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
