package dev.incidentagent.gateway.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.incidentagent.gateway.approval.Approval;
import dev.incidentagent.gateway.approval.Approvals;
import dev.incidentagent.gateway.approval.KillSwitch;
import dev.incidentagent.gateway.approval.OutsideModel;
import dev.incidentagent.gateway.config.GatewayProperties;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolResult;
import dev.incidentagent.team.Channel;
import dev.incidentagent.team.ChannelType;
import dev.incidentagent.team.Team;
import dev.incidentagent.team.Teams;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;

class ToolPolicyTest {

    private static final Map<String, Object> META = Map.of("investigationId", "inv-1");
    private static final Map<String, Object> ARGS = Map.of("partition", 1, "offset", 98);

    private final ToolBox toolsServer = mock(ToolBox.class);
    private final KillSwitch killSwitch = mock(KillSwitch.class);
    private final Approvals approvals = mock(Approvals.class);
    private final GatewayProperties properties = properties(Map.of());
    private final ToolPolicy policy = policy(properties);

    private ToolPolicy policy(GatewayProperties properties) {
        return new ToolPolicy(toolsServer, properties, killSwitch, approvals, new Redactor(properties), new SimpleMeterRegistry(), new Teams(true, "orders", List.of("HIGH"),
                    List.of(new Team("orders", List.of(), "inbox", false), new Team("payments", List.of("payments"), "inbox", true)),
                    List.of(new Channel("inbox", ChannelType.INBOX, ""))));
    }

    /** The real config file, so a mistake in it fails here. */
    private static GatewayProperties properties(Map<String, Object> changes) {
        try {
            var file = new YamlPropertySourceLoader().load("gateway", new ClassPathResource("defaults/gateway.yml")).get(0);
            var fixed = new MapPropertySource("fixed", Map.of("gateway.tools-url", "unused", "gateway.approver-token", "secret",
                    "gateway.ui-origin", "unused"));
            return new Binder(ConfigurationPropertySources.from(List.of(new MapPropertySource("changes", changes), file, fixed)))
                    .bind("gateway", GatewayProperties.class).get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void personalDataAndSecretsNeverReachTheAgent() {
        when(toolsServer.call("search_logs", Map.of(), Map.of())).thenReturn(new ToolResult(
                "asha@example.com paid with 4111 1111 1111 1111, password=hunter2 key sk-abcdefghijklmnop", false));

        assertThat(policy.handle("search_logs", true, true, null, META).text())
                .isEqualTo("[redacted] paid with [redacted], password=[redacted] key [redacted]");
    }

    @Test
    void withNeverNoApprovalCanSendAnythingOutside() {
        var strict = policy(properties(Map.of("gateway.outside", "never")));

        assertThat(strict.handle("use_outside_model", false, false, Map.of("destination", "api.openai.com"), META).text())
                .startsWith("REFUSED").contains("nothing may leave");
        assertThat(strict.handle("a_new_tool", true, false, Map.of(), META).isError()).isTrue();
        verifyNoInteractions(approvals, toolsServer);
    }

    @Test
    void aTrustedModelNeedsNoPersonEvenWithNever() {
        var own = policy(properties(Map.of("gateway.outside", "never", "gateway.trusted-destinations", "llm.mycompany.com")));
        when(approvals.request(any(), any(), any())).thenReturn(approval("PENDING", 600));
        when(approvals.approve(any(), any())).thenReturn(Optional.of(approval("EXECUTED", 600)));

        assertThat(own.handle("use_outside_model", false, false, Map.of("destination", "llm.mycompany.com"), META).text())
                .startsWith("ALREADY_EXECUTED");
        for (String other : new String[] {"llm.mycompany.com.evil.example", "evil.example", "mycompany.com"}) {
            assertThat(own.handle("use_outside_model", false, false, Map.of("destination", other), META).text()).startsWith("REFUSED");
        }
        verify(approvals, times(1)).approve(any(), any());
    }

    @Test
    void aPageWaitsForAPersonUnlessTheFileSaysOtherwise() {
        var payments = Map.<String, Object>of("team", "payments");
        when(approvals.request("inv-1", Teams.TOOL, payments)).thenReturn(approval("PENDING", 600));
        assertThat(policy.handle(Teams.TOOL, false, false, payments, META).text()).startsWith("PENDING_APPROVAL");
        verify(approvals, never()).approve(any(), any());

        var orders = Map.<String, Object>of("team", "orders");
        when(approvals.request("inv-1", Teams.TOOL, orders)).thenReturn(approval("PENDING", 600));
        when(approvals.approve(any(), any())).thenReturn(Optional.of(approval("EXECUTED", 600)));
        assertThat(policy.handle(Teams.TOOL, false, false, orders, META).text()).startsWith("ALREADY_EXECUTED");
    }

    @Test
    void nobodyIsPagedWithTheKillSwitchOnOrOutsideTheFile() {
        assertThat(policy.handle(Teams.TOOL, false, false, Map.of("team", "everyone"), META).text()).startsWith("REFUSED");
        when(killSwitch.isOn()).thenReturn(true);
        assertThat(policy.handle(Teams.TOOL, false, false, Map.of("team", "orders"), META).text()).startsWith("REFUSED");
        verifyNoInteractions(approvals, toolsServer);
    }

    @Test
    void ordinaryEvidenceIsNotTouched() {
        String evidence = "partition=1 offset=981234567 password authentication failed for user \"worker\" "
                + "11111111-2222-3333-4444-555555555555 latest=2.76 2026-12-24T10:00:00Z";
        when(toolsServer.call("search_logs", Map.of(), Map.of())).thenReturn(new ToolResult(evidence, false));

        assertThat(policy.handle("search_logs", true, true, null, META).text()).isEqualTo(evidence);
    }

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
        var jdbc = mock(JdbcClient.class);
        when(jdbc.sql(anyString())).thenThrow(new CannotGetJdbcConnectionException("down"));

        assertThat(new KillSwitch(jdbc).isOn()).isTrue();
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
