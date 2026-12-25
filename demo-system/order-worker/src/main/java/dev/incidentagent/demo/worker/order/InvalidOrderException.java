package dev.incidentagent.demo.worker.order;

/** A record that is no valid order. Trying it again never helps. */
public class InvalidOrderException extends RuntimeException {

    public InvalidOrderException(String message, Throwable cause) {
        super(message, cause);
    }
}
