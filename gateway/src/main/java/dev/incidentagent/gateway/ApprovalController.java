package dev.incidentagent.gateway;

import dev.incidentagent.gateway.Approvals.Approval;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** For people, through the web page. Decisions need the approver token. */
@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "${gateway.ui-origin}")
class ApprovalController {

    record Decision(String person) {
    }

    record Switch(boolean on) {
    }

    private final Approvals approvals;
    private final KillSwitch killSwitch;
    private final GatewayProperties properties;

    ApprovalController(Approvals approvals, KillSwitch killSwitch, GatewayProperties properties) {
        this.approvals = approvals;
        this.killSwitch = killSwitch;
        this.properties = properties;
    }

    @GetMapping("/approvals")
    List<Approval> latest() {
        return approvals.latest();
    }

    @PostMapping("/approvals/{id}/approve")
    Approval approve(@PathVariable UUID id, @RequestHeader("X-Approver-Token") String token, @RequestBody Decision by) {
        requireApprover(token);
        try {
            return approvals.approve(id, by.person()).orElseThrow(ApprovalController::notPending);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    @PostMapping("/approvals/{id}/reject")
    Approval reject(@PathVariable UUID id, @RequestHeader("X-Approver-Token") String token, @RequestBody Decision by) {
        requireApprover(token);
        return approvals.reject(id, by.person()).orElseThrow(ApprovalController::notPending);
    }

    @GetMapping("/kill-switch")
    Map<String, Boolean> killSwitch() {
        return Map.of("on", killSwitch.isOn());
    }

    @PutMapping("/kill-switch")
    void setKillSwitch(@RequestHeader("X-Approver-Token") String token, @RequestBody Switch state) {
        requireApprover(token);
        killSwitch.set(state.on());
    }

    private void requireApprover(String token) {
        if (!MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                properties.approverToken().getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private static ResponseStatusException notPending() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Not pending: already decided or expired");
    }
}
