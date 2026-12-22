package dev.incidentagent.demo.worker;

class InvalidOrderException extends RuntimeException {

    InvalidOrderException(String message, Throwable cause) {
        super(message, cause);
    }
}
