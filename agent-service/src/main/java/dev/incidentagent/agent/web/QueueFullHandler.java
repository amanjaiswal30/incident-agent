package dev.incidentagent.agent.web;

import dev.incidentagent.agent.queue.QueueFullException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Answers 503 when too many investigations wait. Alertmanager then sends the alert again, so nothing is lost. */
@RestControllerAdvice
class QueueFullHandler {

    @ExceptionHandler(QueueFullException.class)
    ResponseEntity<Map<String, String>> queueFull(QueueFullException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "60").body(Map.of("message", e.getMessage()));
    }
}
