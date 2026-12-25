package dev.incidentagent.agent.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.incidentagent.agent.config.TestConfig;
import dev.incidentagent.agent.followup.Paging;
import dev.incidentagent.agent.followup.TeamPage;
import dev.incidentagent.agent.llm.LocalModel;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.ToolResult;
import dev.incidentagent.mcp.Unavailable;
import dev.incidentagent.team.Teams;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SourceWatchTest {

    private static final UUID NOTICE = UUID.randomUUID();

    private final SourceStore store = mock(SourceStore.class);
    private final ToolBox gateway = mock(ToolBox.class);
    private final Paging paging = mock(Paging.class);
    private final LocalModel model = mock(LocalModel.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final SourceWatch watch = new SourceWatch(store, gateway, paging, model, TestConfig.with(Map.of()), metrics);

    @BeforeEach
    void answers() {
        when(store.up(anyString())).thenReturn(Optional.empty());
        when(paging.onCall(anyString())).thenReturn(new TeamPage("orders-team", ""));
        when(gateway.call(eq(Teams.TOOL), any(), any())).thenReturn(new ToolResult("ALREADY_EXECUTED", false));
        sources("Logs: ok\nPrometheus: ok");
    }

    @Test
    void anOutageIsAnnouncedOnceItIsSent() {
        sources("Logs: ok\nPrometheus: down, refused");
        when(store.due(any(), anyString())).thenReturn(List.of(new OutageNotice("Prometheus", "refused", Instant.now(), NOTICE)));

        watch.check();

        verify(store).down("Prometheus", "refused");
        verify(store).due(eq(Duration.ofMinutes(1)), anyString());
        verify(store).sent(NOTICE);
        assertThat(message()).containsEntry("title", "Not working: Prometheus");
        assertThat(message().get("message").toString()).contains("refused", "DEGRADED", "No alert can fire");
        assertThat(metrics.get("source.up").tag("source", "Prometheus").gauge().value()).isZero();
        assertThat(metrics.get("source.up").tag("source", "Logs").gauge().value()).isOne();
    }

    @Test
    void aNoticeThatWasNotDeliveredIsTriedAgain() {
        when(store.due(any(), anyString())).thenReturn(List.of(new OutageNotice("Kafka", "refused", Instant.now(), NOTICE)));
        when(gateway.call(eq(Teams.TOOL), any(), any())).thenReturn(new ToolResult("REFUSED: the kill switch is on", true));

        watch.check();

        verify(store, never()).sent(any());
    }

    @Test
    void anInvestigationDoesNotWaitBeforeItTells() {
        watch.tellNow(new SourceReport(true, Map.of("Kafka", "refused")));

        verify(store).due(eq(Duration.ZERO), anyString());
    }

    @Test
    void whenItWorksAgainOnlyThoseWhoWereToldHearAboutIt() {
        when(store.up("Kafka")).thenReturn(Optional.of(new Outage(Instant.now().minusSeconds(20), null)));
        watch.check();
        verify(gateway, never()).call(eq(Teams.TOOL), any(), any());

        when(store.up("Kafka")).thenReturn(Optional.of(new Outage(Instant.now().minusSeconds(200), NOTICE)));
        watch.check();
        assertThat(message()).containsEntry("title", "Works again: Kafka");
    }

    @Test
    void withoutTheToolsServerNothingIsClaimedAboutTheOthersAndTheMessageComesLater() {
        when(gateway.call(eq(SourceReport.TOOL), any(), any())).thenThrow(new ToolCallException("refused", null));
        watch.check();
        verify(store).down(eq(Unavailable.TOOLS_SERVER), anyString());
        verify(store, never()).up(anyString());

        org.mockito.Mockito.reset(gateway);
        answers();
        when(store.up(Unavailable.TOOLS_SERVER)).thenReturn(Optional.of(new Outage(Instant.now().minusSeconds(200), null)));
        watch.check();
        assertThat(message().get("message").toString()).contains("for 3 min", "could not be sent earlier");
    }

    @Test
    void aLocalModelThatIsNotRunningIsAnnouncedToo() {
        when(model.used()).thenReturn(true);
        when(model.problem()).thenReturn("Ollama doesn't answer");
        when(store.due(any(), anyString())).thenReturn(List.of(new OutageNotice(LocalModel.NAME, "Ollama doesn't answer", Instant.now(), NOTICE)));

        watch.check();

        verify(store).down(LocalModel.NAME, "Ollama doesn't answer");
        assertThat(message().get("message").toString()).contains("Nothing can be investigated").doesNotContain("DEGRADED");
    }

    @Test
    void aRecordedCaseSaysNothingAboutTheLiveSources() {
        sources("recorded case: every source is in the recording");

        watch.check();

        verify(store, never()).up(anyString());
        verify(store, never()).down(anyString(), anyString());
    }

    @Test
    void anOutageOfTheToolsServerIsRecognisedInTheGatewaysAnswer() {
        var report = SourceReport.parse(Unavailable.answer(Unavailable.TOOLS_SERVER, "timeout"), true);

        assertThat(report.nothingAnswers()).isTrue();
        assertThat(report.describe()).isEqualTo("The tools server does not answer: timeout");
    }

    private void sources(String answer) {
        when(gateway.call(eq(SourceReport.TOOL), any(), any())).thenReturn(new ToolResult(answer, false));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> message() {
        ArgumentCaptor<Map<String, Object>> args = ArgumentCaptor.forClass(Map.class);
        verify(gateway).call(eq(Teams.TOOL), args.capture(), any());
        return args.getValue();
    }
}
