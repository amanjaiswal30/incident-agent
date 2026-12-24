package dev.incidentagent.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.incidentagent.agent.Diagnosis.Status;
import dev.incidentagent.agent.ModelClient.Reply;
import dev.incidentagent.agent.ModelClient.ToolSpec;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.ToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import tools.jackson.databind.json.JsonMapper;

class InvestigatorTest {

    private static final String GOOD = """
            {"status":"DIAGNOSED","component":"order-worker","faultType":"POISON_MESSAGE","summary":"s",
             "evidence":[{"id":"E1","quote":"partition=1 offset=98 Cannot parse"}],"confidence":"HIGH",
             "proposedAction":{"tool":"skip_to_dlq","partition":1,"offset":98}}""";
    private String lessons = "";
    private static final Alert ALERT = new Alert("firing", Map.of("alertname", "ConsumerLagHigh"), null, null, null);

    private final ScriptedModel model = new ScriptedModel();
    private final FakeTools tools = new FakeTools();
    private final List<String> steps = new ArrayList<>();

    @Test
    void investigatesThenAcceptsARealQuote() {
        model.calls("search_logs", "{\"level\":\"ERROR\"}").submits(GOOD);

        var outcome = run(Strategy.AGENT);

        assertThat(outcome.diagnosis().faultType()).isEqualTo("POISON_MESSAGE");
        assertThat(outcome.toolCalls()).isEqualTo(4);
        assertThat(outcome.tokens()).isEqualTo(new Tokens(20, 12, 0, 2));
        assertThat(tools.called).startsWith("search_logs", "get_consumer_group", "list_changes");
        assertThat(steps).containsExactly("TOOL_CALL", "TOOL_CALL", "TOOL_CALL", "MODEL_CALL", "TOOL_CALL", "MODEL_CALL", "EVIDENCE_CHECK");
    }

    @Test
    void earlierMistakesAreShownButCannotBeQuotedAsEvidence() {
        lessons = "- Concluded BAD_RELEASE in payments, but it was POISON_MESSAGE in order-worker.";
        String quotesTheLesson = GOOD.replace("partition=1 offset=98 Cannot parse", "Concluded BAD_RELEASE in payments");
        model.calls("search_logs", "{}").submits(quotesTheLesson).submits(quotesTheLesson);

        assertThat(run(Strategy.AGENT).diagnosis().status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(model.seen.get(1).getText()).contains("Earlier mistakes", "BAD_RELEASE in payments");
        assertThat(steps.get(0)).isEqualTo("LESSONS");
    }

    @Test
    void rejectsAnInventedQuoteOnceThenGivesUp() {
        String invented = GOOD.replace("Cannot parse", "disk is full");
        model.calls("search_logs", "{}").submits(invented).submits(invented);

        var outcome = run(Strategy.AGENT);

        assertThat(outcome.diagnosis().status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(outcome.problem()).contains("does not appear in that result");
    }

    @Test
    void lettingTheModelCorrectItselfWorks() {
        model.calls("search_logs", "{}").submits(GOOD.replace("\"E1\"", "\"E9\"")).submits(GOOD);

        assertThat(run(Strategy.AGENT).diagnosis().status()).isEqualTo(Status.DIAGNOSED);
    }

    @Test
    void atTheLimitItIsToldToStopWithTheSameToolsSoTheCacheStillWorks() {
        for (int i = 0; i < 3; i++) model.calls("search_logs", "{}");
        model.submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        var outcome = run(Strategy.AGENT);

        assertThat(outcome.toolCalls()).isEqualTo(6);
        assertThat(model.offered).hasSize(4).containsOnly(List.of("search_logs", "submit_diagnosis"));
    }

    @Test
    void aModelThatIgnoresTheLimitRunsNothingAndIsLeftWithOnlySubmit() {
        for (int i = 0; i < 4; i++) model.calls("search_logs", "{}");
        model.submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        assertThat(run(Strategy.AGENT).toolCalls()).isEqualTo(6);
        assertThat(tools.called).hasSize(6);
        assertThat(model.lastToolResponses().get(0)).startsWith("Not run");
        assertThat(model.offered.get(4)).containsExactly("submit_diagnosis");
    }

    @Test
    void manyCallsInOneReplyCannotPassTheLimit() {
        model.repliesWith(java.util.stream.IntStream.range(0, 9)
                .mapToObj(i -> new ToolCall("c" + i, "function", "search_logs", "{}")).toList());
        model.submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        assertThat(run(Strategy.AGENT).toolCalls()).isEqualTo(6);
        // Every call still gets an answer, which model APIs require.
        assertThat(model.lastToolResponses()).hasSize(9);
    }

    @Test
    void writeToolsAreNeverOfferedOrRun() {
        model.calls("skip_to_dlq", "{\"partition\":1,\"offset\":98}")
                .submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        run(Strategy.AGENT);

        assertThat(model.offered.get(0)).doesNotContain("skip_to_dlq");
        assertThat(tools.called).doesNotContain("skip_to_dlq");
    }

    @Test
    void aToolFailureBecomesAResultInsteadOfEndingTheRun() {
        tools.failing = true;
        model.calls("search_logs", "{}").submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        assertThat(run(Strategy.AGENT).diagnosis().status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(model.lastToolResponses().get(0)).contains("ERROR: the tool did not answer");
    }

    @Test
    void badArgumentsAreReportedToTheModel() {
        model.calls("search_logs", "{oops").submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        run(Strategy.AGENT);

        assertThat(model.lastToolResponses().get(0)).contains("not valid JSON");
    }

    @Test
    void remindsAModelThatOnlyTalksThenStops() {
        model.says("I think it is Kafka.").says("Still Kafka.");

        assertThat(run(Strategy.AGENT).problem()).contains("without submitting");
    }

    @Test
    void baselinesGetTheirEvidenceUpFrontAndNoTools() {
        model.submits(GOOD);

        var outcome = run(Strategy.SINGLE_PROMPT);

        assertThat(outcome.diagnosis().status()).isEqualTo(Status.DIAGNOSED);
        assertThat(tools.called).hasSize(5);
        assertThat(model.offered.get(0)).containsExactly("submit_diagnosis");
    }

    @Test
    void anActionMustTargetSomethingSeenInAResult() {
        var results = Map.of("E1", new EvidenceCheck.Result("search_logs", "partition=1 offset=98 Cannot parse"));
        var json = JsonMapper.builder().build();

        assertThat(EvidenceCheck.problems(json.readValue(GOOD, Diagnosis.class), results, limits().system())).isEmpty();
        assertThat(EvidenceCheck.problems(json.readValue(GOOD.replace("\"offset\":98", "\"offset\":9"),
                Diagnosis.class), results, limits().system())).containsExactly("no result shows partition=1 offset=9");
        var runbook = Map.of("E1", new EvidenceCheck.Result("search_knowledge", "partition=1 offset=98 Cannot parse"));
        assertThat(EvidenceCheck.problems(json.readValue(GOOD, Diagnosis.class), runbook, limits().system()))
                .containsExactly("E1 is a runbook, which is advice and not evidence");
    }

    @Test
    void answersOutsideTheConfiguredListsAreRejected() {
        var results = Map.of("E1", new EvidenceCheck.Result("search_logs", "partition=1 offset=98 Cannot parse"));
        var json = JsonMapper.builder().build();

        assertThat(EvidenceCheck.problems(json.readValue(GOOD.replace("order-worker", "fridge").replace("POISON_MESSAGE", "GREMLINS"),
                Diagnosis.class), results, limits().system()))
                .containsExactly("component must be one of the listed values", "faultType must be one of the listed values");
        assertThat(EvidenceCheck.problems(json.readValue(GOOD.replace("\"skip_to_dlq\",\"partition\":1,\"offset\":98",
                "\"restart_service\",\"service\":\"postgres\""), Diagnosis.class), results, limits().system()))
                .containsExactly("restart_service needs one of these services: order-api, order-worker");
    }

    @Test
    void theStoredVersionChangesWithTheSettingsThatInfluenceTheResult() {
        String version = Prompts.version(TestConfig.with(Map.of()));

        assertThat(Prompts.version(TestConfig.with(Map.of()))).isEqualTo(version);
        assertThat(Prompts.version(TestConfig.with(Map.of("agent.limits.max-tool-calls", 5)))).isNotEqualTo(version);
        assertThat(Prompts.version(TestConfig.with(Map.of("agent.system.description", "Another system")))).isNotEqualTo(version);
        assertThat(Prompts.version(TestConfig.with(Map.of("agent.queue.workers", 9)))).isEqualTo(version);
    }

    @Test
    void aMistypedSettingIsReported() {
        assertThatThrownBy(() -> TestConfig.with(Map.of("agent.limits.max-tol-calls", 5))).hasStackTraceContaining("max-tol-calls");
    }

    private Investigator.Outcome run(Strategy strategy) {
        var limits = limits();
        return new Investigator(model, tools, limits, JsonMapper.builder().build())
                .investigate("run-1", ALERT, strategy, true, lessons, (kind, name, id, request, response, ms) -> steps.add(kind));
    }

    private static AgentProperties limits() {
        return TestConfig.with(Map.of("agent.limits.max-tool-calls", 6, "agent.limits.max-tokens", 1_000_000));
    }

    private static class FakeTools implements ToolBox {
        final List<String> called = new ArrayList<>();
        boolean failing;

        @Override
        public List<Tool> list() {
            return List.of(tool("search_logs", true), tool("skip_to_dlq", false));
        }

        private static Tool tool(String name, boolean readOnly) {
            return new Tool(name, null, name, Map.of("type", "object"), null,
                    new ToolAnnotations(null, readOnly, !readOnly, null, null, null), null, null);
        }

        @Override
        public ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta) {
            called.add(tool);
            if (failing) throw new ToolCallException("timeout", null);
            return new ToolResult("12:00:00 ERROR order-worker partition=1 offset=98 Cannot parse", false);
        }
    }

    private static class ScriptedModel extends ModelClient {
        private final Deque<AssistantMessage> replies = new ArrayDeque<>();
        final List<List<String>> offered = new ArrayList<>();
        private List<Message> seen = List.of();

        ScriptedModel() {
            super(null, limits());
        }

        ScriptedModel calls(String tool, String args) {
            return repliesWith(List.of(new ToolCall("c" + replies.size(), "function", tool, args)));
        }

        ScriptedModel submits(String diagnosis) {
            return calls("submit_diagnosis", diagnosis);
        }

        ScriptedModel says(String text) {
            replies.add(new AssistantMessage(text));
            return this;
        }

        ScriptedModel repliesWith(List<ToolCall> calls) {
            replies.add(AssistantMessage.builder().content("").toolCalls(calls).build());
            return this;
        }

        List<String> lastToolResponses() {
            return seen.stream().filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast)
                    .reduce((a, b) -> b).orElseThrow().getResponses().stream()
                    .map(ToolResponseMessage.ToolResponse::responseData).toList();
        }

        @Override
        Reply ask(List<Message> messages, List<ToolSpec> tools) {
            seen = List.copyOf(messages);
            offered.add(tools.stream().map(ToolSpec::name).toList());
            return new Reply(replies.remove(), new Tokens(10, 6, 0, 1));
        }
    }
}
