package dev.incidentagent.gateway.approval;

import java.time.Instant;
import java.util.UUID;

public record Approval(UUID id, String investigationId, String tool, String args, String argsHash, String status,
        String decidedBy, String result, Instant expiresAt) {
}
