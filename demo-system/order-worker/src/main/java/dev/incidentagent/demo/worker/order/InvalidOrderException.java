package dev.incidentagent.demo.worker.order;

public class InvalidOrderException extends RuntimeException {

    public InvalidOrderException(String message, Throwable cause) {
        super(message, cause);
    }
}
