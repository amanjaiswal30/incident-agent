package dev.incidentagent.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Blocks every write when on. If Redis can't be read, the switch counts as on. */
@Component
class KillSwitch {

    private static final Logger log = LoggerFactory.getLogger(KillSwitch.class);
    private static final String KEY = "gateway:kill-switch";

    private final StringRedisTemplate redis;

    KillSwitch(StringRedisTemplate redis) {
        this.redis = redis;
    }

    boolean isOn() {
        try {
            return "on".equals(redis.opsForValue().get(KEY));
        } catch (RuntimeException e) {
            log.warn("Kill switch can't be read, so writes are blocked: {}", e.getMessage());
            return true;
        }
    }

    void set(boolean on) {
        redis.opsForValue().set(KEY, on ? "on" : "off");
    }
}
