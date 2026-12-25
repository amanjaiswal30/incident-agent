package dev.incidentagent.demo.worker.admin;

import dev.incidentagent.demo.worker.consumer.FailedRecords;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.stereotype.Component;

/**
 * Skips one failing record. The listener does the work on its next retry: it copies the record to the
 * dead-letter topic and returns normally, so the offset moves on. Kafka would reject an offset change
 * from outside while the consumer group is active.
 */
@Component
@Endpoint(id = "skiprecord")
class SkipRecordEndpoint {

    private final FailedRecords failedRecords;

    SkipRecordEndpoint(FailedRecords failedRecords) {
        this.failedRecords = failedRecords;
    }

    @WriteOperation
    WebEndpointResponse<String> skip(int partition, long offset) {
        return failedRecords.requestSkip(partition, offset)
                ? new WebEndpointResponse<>("skip requested", 202)
                : new WebEndpointResponse<>("partition " + partition + " is not failing at offset " + offset, 409);
    }
}
