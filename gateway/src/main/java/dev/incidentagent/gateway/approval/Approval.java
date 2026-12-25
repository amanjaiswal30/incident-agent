package dev.incidentagent.gateway.approval;

import java.time.Instant;
import java.util.UUID;

/**
 * One action that needs a person.
 *
 * @param argsHash fingerprint of the exact arguments, so an approval can't be used for anything else
 */
public record Approval(UUID id, String investigationId, String tool, String args, String argsHash, String status,
        String decidedBy, String result, Instant expiresAt) {
}
