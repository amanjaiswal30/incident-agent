package dev.incidentagent.gateway;

import dev.incidentagent.gateway.Approvals.Approval;
import dev.incidentagent.mcp.BearerTokenFilter;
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

    private static final String TOKEN = "X-Approver-Token";

    record Decision(String person) {
    }

    record Switch(boolean on, String person) {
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
    List<Approval> latest(@RequestHeader(value = TOKEN, required = false) String token) {
        requireReader(token);
        return approvals.latest();
    }

    @PostMapping("/approvals/{id}/approve")
    Approval approve(@PathVariable UUID id, @RequestHeader(TOKEN) String token, @RequestBody Decision by) {
        requireApprover(token);
        requirePerson(by.person());
        try {
            return approvals.approve(id, by.person()).orElseThrow(ApprovalController::notPending);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    @PostMapping("/approvals/{id}/reject")
    Approval reject(@PathVariable UUID id, @RequestHeader(TOKEN) String token, @RequestBody Decision by) {
        requireApprover(token);
        requirePerson(by.person());
        return approvals.reject(id, by.person()).orElseThrow(ApprovalController::notPending);
    }

    /** What may leave without a person. The evaluation scripts ask, so they don't ask people for nothing. */
    @GetMapping("/policy")
    Map<String, Object> policy(@RequestHeader(value = TOKEN, required = false) String token) {
        requireReader(token);
        return Map.of("outside", properties.outside(), "trustedDestinations", properties.trustedDestinations());
    }

    @GetMapping("/kill-switch")
    Map<String, Boolean> killSwitch(@RequestHeader(value = TOKEN, required = false) String token) {
        requireReader(token);
        return Map.of("on", killSwitch.isOn());
    }

    @PutMapping("/kill-switch")
    void setKillSwitch(@RequestHeader(TOKEN) String token, @RequestBody Switch state) {
        requireApprover(token);
        killSwitch.set(state.on(), state.person() == null || state.person().isBlank() ? "unnamed" : state.person().trim());
    }

    private void requireApprover(String token) {
        if (!BearerTokenFilter.same(token, properties.approverToken())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private void requireReader(String token) {
        if (!properties.openReads()) requireApprover(token);
    }

    /** The name is what the record of a decision is worth. */
    private static void requirePerson(String person) {
        if (person == null || person.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "person is required");
    }

    private static ResponseStatusException notPending() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Not pending: already decided or expired");
    }
}
