package dev.incidentagent.gateway.approval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Blocks every write when on. If the database can't be read, the switch counts as on. */
@Component
public class KillSwitch {

    private static final Logger log = LoggerFactory.getLogger(KillSwitch.class);

    private final JdbcClient jdbc;

    public KillSwitch(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isOn() {
        try {
            return jdbc.sql("SELECT is_on FROM kill_switch").query(Boolean.class).single();
        } catch (RuntimeException e) {
            log.warn("Kill switch can't be read, so writes are blocked: {}", e.getMessage());
            return true;
        }
    }

    void set(boolean on, String person) {
        jdbc.sql("UPDATE kill_switch SET is_on = :on, changed_by = :person, changed_at = now()")
                .param("on", on).param("person", person).update();
        log.warn("Kill switch turned {} by {}", on ? "on" : "off", person);
    }
}
