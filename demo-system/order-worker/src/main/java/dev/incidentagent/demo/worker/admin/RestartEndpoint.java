package dev.incidentagent.demo.worker.admin;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.stereotype.Component;

/** Stops the process; Docker's restart policy starts it again and it re-reads its configuration. */
@Component
@Endpoint(id = "restart")
class RestartEndpoint {

    @WriteOperation
    String restart() {
        var exit = new Thread(() -> {
            try {
                Thread.sleep(300); // Lets the HTTP response leave first.
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(0);
        });
        exit.start();
        return "restarting";
    }
}
