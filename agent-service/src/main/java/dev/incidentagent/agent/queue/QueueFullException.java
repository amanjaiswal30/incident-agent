package dev.incidentagent.agent.queue;

/** Too much is waiting already. The caller should try again later. */
public class QueueFullException extends RuntimeException {
    public QueueFullException(int waiting) {
        super(waiting + " investigations are waiting already");
    }
}
