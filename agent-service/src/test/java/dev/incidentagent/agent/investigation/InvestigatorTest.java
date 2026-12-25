package dev.incidentagent.agent.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.config.TestConfig;
import dev.incidentagent.agent.llm.ModelClient;
import dev.incidentagent.agent.llm.ModelReply;
import dev.incidentagent.agent.llm.Tokens;
import dev.incidentagent.agent.llm.ToolSpec;
import dev.incidentagent.agent.store.InvestigationOptions;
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
    private Briefing briefing = Briefing.EMPTY;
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
        assertThat(steps).containsExactly("SOURCE_CHECK", "TOOL_CALL", "TOOL_CALL", "TOOL_CALL", "MODEL_CALL", "TOOL_CALL", "MODEL_CALL", "EVIDENCE_CHECK");
    }

    @Test
    void earlierMistakesAreShownButCannotBeQuotedAsEvidence() {
        briefing = new Briefing(null, "- Concluded BAD_RELEASE in payments, but it was POISON_MESSAGE in order-worker.", List.of(), List.of());
        String quotesTheLesson = GOOD.replace("partition=1 offset=98 Cannot parse", "Concluded BAD_RELEASE in payments");
        model.calls("search_logs", "{}").submits(quotesTheLesson).submits(quotesTheLesson);

        assertThat(run(Strategy.AGENT).diagnosis().status()).isEqualTo(DiagnosisStatus.INSUFFICIENT_EVIDENCE);
        assertThat(model.seen.get(1).getText()).contains("Earlier mistakes", "BAD_RELEASE in payments");
        assertThat(steps.get(1)).isEqualTo("LESSONS");
    }

    @Test
    void rejectsAnInventedQuoteOnceThenGivesUp() {
        String invented = GOOD.replace("Cannot parse", "disk is full");
        model.calls("search_logs", "{}").submits(invented).submits(invented);

        var outcome = run(Strategy.AGENT);

        assertThat(outcome.diagnosis().status()).isEqualTo(DiagnosisStatus.INSUFFICIENT_EVIDENCE);
        assertThat(outcome.problem()).contains("does not appear in that result");
    }

    @Test
    void lettingTheModelCorrectItselfWorks() {
        model.calls("search_logs", "{}").submits(GOOD.replace("\"E1\"", "\"E9\"")).submits(GOOD);

        assertThat(run(Strategy.AGENT).diagnosis().status()).isEqualTo(DiagnosisStatus.DIAGNOSED);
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

        assertThat(run(Strategy.AGENT).diagnosis().status()).isEqualTo(DiagnosisStatus.INSUFFICIENT_EVIDENCE);
        assertThat(model.lastToolResponses().get(0)).contains("ERROR: bad input");
    }

    @Test
    void aShortHiccupIsOvercomeByASecondTry() {
        tools.hiccups = 1;
        model.submits(GOOD);

        var outcome = run(Strategy.AGENT);

        assertThat(outcome.diagnosis().status()).isEqualTo(DiagnosisStatus.DIAGNOSED);
        assertThat(outcome.diagnosis().notChecked()).isEmpty();
        assertThat(tools.called).startsWith("search_logs", "search_logs");
    }

    @Test
    void aSourceThatIsDownIsSkippedAndNamed() {
        briefing = withRunbook(List.of(), List.of());
        tools.down = java.util.Set.of("query_metric");
        for (int i = 0; i < 4; i++) model.calls("run_step", "{}");
        model.submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        var outcome = run(Strategy.AGENT, 20);

        // Two tries for the first metric, none for the five that follow.
        assertThat(tools.called.stream().filter("query_metric"::equals)).hasSize(2);
        assertThat(outcome.diagnosis().notChecked()).containsExactly("Prometheus");
        assertThat(model.lastToolResponses().get(0)).contains("was not asked again");
    }

    @Test
    void itCannotCallTheSystemHealthyWhileASourceIsDown() {
        tools.down = java.util.Set.of("list_changes");
        String healthy = GOOD.replace("DIAGNOSED", "NO_FAULT").replaceAll(",\\s*\"proposedAction.*", "}");
        model.submits(healthy).submits(healthy);

        assertThat(run(Strategy.AGENT).problem()).contains("NO_FAULT is not possible", "Change history");
    }

    @Test
    void anOutageCannotBeQuotedAsEvidence() {
        var results = Map.of("E1", new ToolOutput("query_metric", "UNAVAILABLE: Prometheus did not answer. refused"));
        var diagnosis = JsonMapper.builder().build().readValue(GOOD.replace("partition=1 offset=98 Cannot parse",
                "Prometheus did not answer").replaceAll(",\\s*\"proposedAction.*", "}"), Diagnosis.class);

        assertThat(EvidenceCheck.problems(diagnosis, results, limits().system()))
                .containsExactly("E1 is not evidence, because the source did not answer");
    }

    @Test
    void withoutAnyToolTheModelIsNotEvenAsked() {
        tools.unreachable = true;

        var outcome = run(Strategy.AGENT);

        assertThat(outcome.problem()).contains("No tool answered");
        assertThat(outcome.tokens()).isEqualTo(Tokens.NONE);
        assertThat(tools.called).containsOnly("check_sources");
        assertThat(steps).containsExactly("SOURCE_CHECK");
    }

    @Test
    void theToolsServerCanAlsoFailAfterTheCheck() {
        tools.unreachable = true;
        tools.checkAnswers = true;

        assertThat(run(Strategy.AGENT).problem()).contains("No tool answered");
        assertThat(tools.called).containsOnly("search_logs");
    }

    @Test
    void aSourceThatIsDownAtTheStartIsNeverAskedAndTheModelIsTold() {
        tools.sources = "Logs: ok\nPrometheus: down, no answer within 5 seconds";
        model.submits(GOOD);

        var outcome = run(Strategy.SINGLE_PROMPT);

        assertThat(tools.called).doesNotContain("query_metric");
        assertThat(model.seen.get(1).getText()).contains("This investigation is degraded", "not offered: Prometheus.");
        assertThat(outcome.diagnosis().status()).isEqualTo(DiagnosisStatus.DIAGNOSED);
        assertThat(outcome.diagnosis().notChecked()).containsExactly("Prometheus");
    }

    @Test
    void theReasonIsShownToPeopleAndNotToTheTool() {
        model.calls("search_logs", "{\"level\":\"ERROR\",\"why\":\"One partition is stuck.\"}").submits(GOOD);

        run(Strategy.AGENT);

        assertThat(steps).containsSubsequence("MODEL_CALL", "THOUGHT", "TOOL_CALL");
        assertThat(tools.lastArgs).containsExactly(Map.entry("level", "ERROR"));
        assertThat(model.forms.get(0)).contains("\"required\":[\"why\"]");
    }

    @Test
    void theModelIsOfferedOnlyToolsThatWork() {
        tools.offersMetrics = true;
        tools.sources = "Prometheus: down, refused";
        model.submits(GOOD);

        run(Strategy.AGENT);

        assertThat(model.offered.get(0)).containsExactly("search_logs", "submit_diagnosis");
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

        assertThat(outcome.diagnosis().status()).isEqualTo(DiagnosisStatus.DIAGNOSED);
        assertThat(tools.called).hasSize(5);
        assertThat(model.offered.get(0)).containsExactly("submit_diagnosis");
    }

    @Test
    void anActionMustTargetSomethingSeenInAResult() {
        var results = Map.of("E1", new ToolOutput("search_logs", "partition=1 offset=98 Cannot parse"));
        var json = JsonMapper.builder().build();

        assertThat(EvidenceCheck.problems(json.readValue(GOOD, Diagnosis.class), results, limits().system())).isEmpty();
        assertThat(EvidenceCheck.problems(json.readValue(GOOD.replace("\"offset\":98", "\"offset\":9"),
                Diagnosis.class), results, limits().system())).containsExactly("no result shows partition=1 offset=9");
        var runbook = Map.of("E1", new ToolOutput("search_knowledge", "partition=1 offset=98 Cannot parse"));
        assertThat(EvidenceCheck.problems(json.readValue(GOOD, Diagnosis.class), runbook, limits().system()))
                .containsExactly("E1 is a runbook, which is advice and not evidence");
    }

    @Test
    void answersOutsideTheConfiguredListsAreRejected() {
        var results = Map.of("E1", new ToolOutput("search_logs", "partition=1 offset=98 Cannot parse"));
        var json = JsonMapper.builder().build();

        assertThat(EvidenceCheck.problems(json.readValue(GOOD.replace("order-worker", "fridge").replace("POISON_MESSAGE", "GREMLINS"),
                Diagnosis.class), results, limits().system()))
                .containsExactly("component must be one of the listed values", "faultType must be one of the listed values");
        assertThat(EvidenceCheck.problems(json.readValue(GOOD.replace("\"skip_to_dlq\",\"partition\":1,\"offset\":98",
                "\"restart_service\",\"service\":\"postgres\""), Diagnosis.class), results, limits().system()))
                .containsExactly("restart_service needs one of these services: order-api, order-worker");
    }

    @Test
    void aRunbookIsFollowedStepByStep() {
        briefing = withRunbook(List.of(), List.of());
        model.calls("run_step", "{}").calls("run_step", "{\"step\": 9}").submits(GOOD);

        run(Strategy.AGENT);

        // Step 1 ran before the model was asked, step 2 because it asked for the next one.
        assertThat(tools.called).containsExactly("get_consumer_group", "search_logs", "list_changes");
        assertThat(steps).startsWith("SOURCE_CHECK", "RUNBOOK", "TOOL_CALL", "TOOL_CALL", "MODEL_CALL", "RUNBOOK", "TOOL_CALL");
        assertThat(model.offered.get(0)).contains("run_step");
        assertThat(model.lastToolResponses().get(0)).contains("no such step", "Steps left: 3, 4, 5");
    }

    @Test
    void theStepForAConfirmedCauseRunsFirstAndTheKnownFixIsShown() {
        var fix = new ProposedAction("rollback_change", null, null, null, "chg-1");
        briefing = withRunbook(List.of(new KnownCause("HOT_PARTITION in clients", "one key", 3, null),
                new KnownCause("BAD_RELEASE in order-worker", "", 1, fix)), List.of());
        model.submits(GOOD).submits(GOOD);

        run(Strategy.AGENT);

        assertThat(tools.called).containsExactly("query_metric", "query_metric");
        assertThat(model.seen.get(1).getText()).contains("HOT_PARTITION in clients (3 times). How to tell: one key",
                "BAD_RELEASE in order-worker. Fixed by rollback_change.", "Runbook step 5", "Steps left: 1, 2, 3, 4");
    }

    @Test
    void itCannotGiveUpBeforeEveryStepWasRun() {
        briefing = withRunbook(List.of(), List.of());
        String givesUp = "{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}";
        model.submits(givesUp).submits(givesUp).submits(givesUp);
        for (int i = 0; i < 4; i++) model.calls("run_step", "{}");
        model.submits(givesUp);

        // Three attempts are not three wrong answers, so the run goes on.
        assertThat(run(Strategy.AGENT, 20).problem()).isNull();
        assertThat(tools.called).hasSize(10);
        assertThat(model.lastToolResponses().get(0)).endsWith("Every step has been run.");
    }

    @Test
    void atTheToolLimitItMayGiveUpWithStepsLeft() {
        briefing = withRunbook(List.of(), List.of());
        for (int i = 0; i < 3; i++) model.calls("run_step", "{}");
        model.submits("{\"status\":\"INSUFFICIENT_EVIDENCE\",\"summary\":\"s\"}");

        var outcome = run(Strategy.AGENT);

        assertThat(outcome.toolCalls()).isEqualTo(6);
        assertThat(outcome.problem()).isNull();
    }

    @Test
    void anActionThatDidNotHelpIsNotProposedAgain() {
        var diagnosis = JsonMapper.builder().build().readValue(GOOD, Diagnosis.class);
        briefing = withRunbook(List.of(), List.of(new EarlierRound(1, diagnosis)));
        String quote = GOOD;
        model.submits(quote).submits(quote);

        assertThat(run(Strategy.AGENT).problem()).contains("tried in an earlier round");
        assertThat(model.seen.get(1).getText()).contains("Already tried", "Round 1 concluded POISON_MESSAGE in order-worker");
    }

    @Test
    void theBaselinesDoNotUseTheRunbook() {
        briefing = withRunbook(List.of(), List.of());
        model.submits(GOOD);

        run(Strategy.SINGLE_PROMPT);

        assertThat(tools.called).hasSize(5);
        assertThat(model.offered.get(0)).containsExactly("submit_diagnosis");
    }

    @Test
    void aRunbookWithAnUnknownCauseStopsTheService() {
        assertThatThrownBy(() -> TestConfig.with(Map.of("agent.runbooks[0].alert", "A", "agent.runbooks[0].steps[0].name", "n",
                "agent.runbooks[0].steps[0].look-for", "l", "agent.runbooks[0].steps[0].checks[0].tool", "t",
                "agent.runbooks[0].steps[0].causes[0]", "GREMLINS"))).hasStackTraceContaining("unknown cause GREMLINS");
    }

    @Test
    void aHiddenCauseIsGoneFromTheRunbookButStillOnTheList() {
        var gap = limits(15).hiding("POISON_MESSAGE", false);

        assertThat(limits(15).runbookFor("ConsumerLagHigh").steps()).hasSize(5);
        assertThat(gap.runbookFor("ConsumerLagHigh").steps()).hasSize(4)
                .noneMatch(step -> step.causes().contains("POISON_MESSAGE"));
        assertThat(gap.runbookFor("OrderTrafficHigh").steps()).hasSize(2);
        assertThat(gap.system().faultNames()).contains("POISON_MESSAGE");
    }

    @Test
    void anUnlistedCauseIsNeitherShownNorAccepted() {
        var unlisted = limits(15).hiding("POISON_MESSAGE", true);
        briefing = new Briefing(unlisted.runbookFor(ALERT.name()), "", List.of(), List.of());
        String other = GOOD.replace("POISON_MESSAGE", "OTHER");
        model.calls("search_logs", "{}").submits(GOOD).submits(other.replace("\"E1\"", "\"E2\""));

        var outcome = run(Strategy.AGENT, unlisted);

        assertThat(outcome.diagnosis().faultType()).isEqualTo("OTHER");
        assertThat(model.seen.get(0).getText()).contains("OTHER").doesNotContain("POISON_MESSAGE");
        assertThat(DiagnosisForm.schemaFor(unlisted.system())).contains("OTHER").doesNotContain("POISON_MESSAGE");
    }

    @Test
    void runsWithLessHelpGetAnotherVersion() {
        assertThat(InvestigationOptions.LIVE.versionSuffix()).isEmpty();
        assertThat(new InvestigationOptions(true, false, false, null, "OTHER", null).versionSuffix()).isEqualTo("+runbook-gap");
        assertThat(new InvestigationOptions(true, false, false, null, "OTHER", true).versionSuffix()).isEqualTo("+unlisted");
    }

    private static Briefing withRunbook(List<KnownCause> known, List<EarlierRound> rounds) {
        return new Briefing(limits(15).runbookFor(ALERT.name()), "", known, rounds);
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

    private InvestigationResult run(Strategy strategy) {
        return run(strategy, 6);
    }

    private InvestigationResult run(Strategy strategy, int maxToolCalls) {
        return run(strategy, limits(maxToolCalls));
    }

    private InvestigationResult run(Strategy strategy, AgentProperties settings) {
        return new Investigator(model, tools, JsonMapper.builder().build())
                .investigate("run-1", ALERT, strategy, true, briefing, (kind, name, id, request, response, ms) -> steps.add(kind),
                        settings);
    }

    private static AgentProperties limits() {
        return limits(6);
    }

    private static AgentProperties limits(int maxToolCalls) {
        return TestConfig.with(Map.of("agent.limits.max-tool-calls", maxToolCalls, "agent.limits.max-tokens", 1_000_000));
    }

    private static class FakeTools implements ToolBox {
        final List<String> called = new ArrayList<>();
        Map<String, Object> lastArgs;
        boolean failing;
        boolean unreachable;
        int hiccups;
        java.util.Set<String> down = java.util.Set.of();
        String sources = "Logs: ok\nPrometheus: ok";
        /** The tools server goes away after the check at the start. */
        boolean checkAnswers;
        boolean offersMetrics;

        @Override
        public List<Tool> list() {
            return offersMetrics ? List.of(tool("query_metric", true), tool("search_logs", true)) : List.of(tool("search_logs", true), tool("check_sources", true), tool("skip_to_dlq", false));
        }

        private static Tool tool(String name, boolean readOnly) {
            return new Tool(name, null, name, Map.of("type", "object"), null,
                    new ToolAnnotations(null, readOnly, !readOnly, null, null, null), null, null);
        }

        @Override
        public ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta) {
            if (tool.equals("check_sources") && (checkAnswers || !unreachable)) return new ToolResult(sources, false);
            called.add(tool);
            lastArgs = args;
            if (failing && called.size() > 3) return new ToolResult("bad input", true);
            if (unreachable) throw new ToolCallException("timeout", null);
            if (down.contains(tool)) return new ToolResult("UNAVAILABLE: " + tool + " did not answer. refused", false);
            if (hiccups-- > 0) return new ToolResult("UNAVAILABLE: " + tool + " did not answer. refused", false);
            return new ToolResult("12:00:00 ERROR order-worker partition=1 offset=98 Cannot parse", false);
        }
    }

    private static class ScriptedModel extends ModelClient {
        private final Deque<AssistantMessage> replies = new ArrayDeque<>();
        final List<List<String>> offered = new ArrayList<>();
        List<String> forms = List.of();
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
        public ModelReply ask(List<Message> messages, List<ToolSpec> tools) {
            seen = List.copyOf(messages);
            forms = tools.stream().map(ToolSpec::inputSchema).toList();
            offered.add(tools.stream().map(ToolSpec::name).toList());
            return new ModelReply(replies.remove(), new Tokens(10, 6, 0, 1));
        }
    }
}
