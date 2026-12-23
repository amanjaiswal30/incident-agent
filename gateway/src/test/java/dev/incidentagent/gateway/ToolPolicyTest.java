package dev.incidentagent.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.incidentagent.gateway.Approvals.Approval;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolResult;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

class ToolPolicyTest {

    private static final Map<String, Object> META = Map.of("investigationId", "inv-1");
    private static final Map<String, Object> ARGS = Map.of("partition", 1, "offset", 98);

    private final ToolBox toolsServer = mock(ToolBox.class);
    private final KillSwitch killSwitch = mock(KillSwitch.class);
    private final Approvals approvals = mock(Approvals.class);
    private final ToolPolicy policy = new ToolPolicy(toolsServer,
            new GatewayProperties("unused", Duration.ofMinutes(10), Set.of("skip_to_dlq"), "secret"), killSwitch, approvals);

    @Test
    void readsPassThrough() {
        when(toolsServer.call("search_logs", Map.of(), Map.of())).thenReturn(new ToolResult("lines", false));

        assertThat(policy.handle("search_logs", true, true, null, META).text()).isEqualTo("lines");
    }

    @Test
    void aWriteIsHeldAndNotRun() {
        when(approvals.request("inv-1", "skip_to_dlq", ARGS)).thenReturn(new Approval(UUID.randomUUID(), "inv-1",
                "skip_to_dlq", "{}", "h", "PENDING", null, null, Instant.now().plusSeconds(600)));

        assertThat(policy.handle("skip_to_dlq", false, true, ARGS, META).text()).startsWith("PENDING_APPROVAL");
        verify(toolsServer, never()).call(anyString(), any(), any());
    }

    @Test
    void aWriteToolStaysAWriteEvenIfTheServerCallsItReadOnly() {
        when(killSwitch.isOn()).thenReturn(true);

        assertThat(policy.handle("skip_to_dlq", true, true, ARGS, META).isError()).isTrue();
        verifyNoInteractions(toolsServer);
    }

    @Test
    void theKillSwitchStopsTheRequestItself() {
        when(killSwitch.isOn()).thenReturn(true);

        assertThat(policy.handle("skip_to_dlq", false, true, ARGS, META).text()).contains("kill switch is on");
        verifyNoInteractions(approvals, toolsServer);
    }

    @Test
    void anUnlistedToolThatIsNotReadOnlyIsRefused() {
        assertThat(policy.handle("drop_table", false, true, ARGS, META).text()).startsWith("REFUSED");
        verifyNoInteractions(approvals, toolsServer);
    }

    @Test
    void aWriteWithoutAnInvestigationIsRefused() {
        assertThat(policy.handle("skip_to_dlq", false, true, ARGS, null).isError()).isTrue();
        verifyNoInteractions(approvals);
    }

    @Test
    void unreadableKillSwitchCountsAsOn() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(new KillSwitch(redis).isOn()).isTrue();
    }

    @Test
    void aReadThatMayReachOutsideNeedsApprovalToo() {
        when(approvals.request("inv-1", "search_web", ARGS)).thenReturn(approval("PENDING", 600));

        assertThat(policy.handle("search_web", true, false, ARGS, META).text()).startsWith("PENDING_APPROVAL");
        verifyNoInteractions(toolsServer);
    }

    @Test
    void anExpiredRequestIsNotPending() {
        when(approvals.request("inv-1", OutsideModel.NAME, ARGS)).thenReturn(approval("PENDING", -1));

        assertThat(policy.handle(OutsideModel.NAME, false, false, ARGS, META).text()).startsWith("ALREADY_EXPIRED");
    }

    private static Approval approval(String status, int secondsLeft) {
        return new Approval(UUID.randomUUID(), "inv-1", "t", "{}", "h", status, null, null,
                Instant.now().plusSeconds(secondsLeft));
    }

    @Test
    void theHashCoversToolAndArguments() {
        String hash = Approvals.hash("skip_to_dlq", "{\"offset\":98}");
        assertThat(Approvals.hash("skip_to_dlq", "{\"offset\":99}")).isNotEqualTo(hash);
        assertThat(Approvals.hash("restart_service", "{\"offset\":98}")).isNotEqualTo(hash);
    }
}
