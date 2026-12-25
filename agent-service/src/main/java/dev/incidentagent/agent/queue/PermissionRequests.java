package dev.incidentagent.agent.queue;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.store.JobQueue;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Investigations that wait until a person allows the use of a model outside this machine. No thread waits for the
 * person. Each waiting investigation is looked at again and again until there is an answer.
 */
@Component
class PermissionRequests {

    private final JobQueue queue;
    private final OutsidePermission permission;
    private final AgentProperties properties;

    PermissionRequests(JobQueue queue, OutsidePermission permission, AgentProperties properties) {
        this.queue = queue;
        this.permission = permission;
        this.properties = properties;
    }

    void check() {
        for (var waiting : queue.waitingForPermission()) {
            var decision = permission.check(waiting.id());
            switch (decision.answer()) {
                case YES -> queue.permitted(waiting.id());
                case NO -> queue.decline(waiting.id(), decision.reason());
                case NOT_YET -> {
                    if (waiting.createdAt().plus(properties.permission().maxWait()).isBefore(Instant.now())) {
                        queue.decline(waiting.id(), "Nobody gave permission in time");
                    }
                }
            }
        }
    }
}
