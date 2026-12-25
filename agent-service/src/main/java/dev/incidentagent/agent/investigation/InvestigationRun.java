package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.config.Limits;
import dev.incidentagent.agent.config.ToolCheck;
import dev.incidentagent.agent.llm.ModelClient;
import dev.incidentagent.agent.llm.ModelReply;
import dev.incidentagent.agent.llm.Tokens;
import dev.incidentagent.agent.llm.ToolSpec;
import dev.incidentagent.mcp.ToolBox;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The investigation loop, and the state of one investigation while it runs.
 *
 * <ol>
 * <li>{@link #run()} checks the sources and writes the opening message: the alert, advice from earlier incidents, and
 *     the results of the first checks.
 * <li>{@link #converse()} is the loop. Each turn sends the whole conversation to the model, runs the tools it asks for
 *     and adds the results to the conversation.
 * <li>It ends when the model submits a diagnosis that passes {@link EvidenceCheck}, or when a limit is reached.
 * </ol>
 */
class InvestigationRun {

    static final String NOT_RUN = "Not run: a limit is reached. Call submit_diagnosis.";
    private static final String NO_TOOL = "No tool answered, so nothing could be checked";
    private static final int MAX_THOUGHT = 500;

    private final Alert alert;
    private final Strategy strategy;
    private final boolean useKnowledge;
    private final Briefing briefing;
    private final Recorder recorder;
    private final ModelClient model;
    private final InvestigationTools tools;
    private final AgentProperties properties;
    private final Limits limits;
    private final JsonMapper json;
    private final Clock clock;
    private final Instant deadline;
    private final EvidenceCollector evidence;
    /** Null if this alert has no runbook, or if this strategy doesn't use it. */
    private final RunbookProgress runbook;

    /** The conversation. The model remembers nothing, so all of it is sent every time. */
    private final List<Message> messages = new ArrayList<>();
    private Tokens tokens = Tokens.NONE;
    private int rejections;
    private String lastProblem;

    InvestigationRun(String id, Alert alert, Strategy strategy, boolean useKnowledge, Briefing briefing, Recorder recorder,
            ModelClient model, ToolBox gateway, InvestigationTools tools, AgentProperties properties, JsonMapper json,
            Clock clock) {
        this.alert = alert;
        this.strategy = strategy;
        this.useKnowledge = useKnowledge;
        this.briefing = briefing;
        this.recorder = recorder;
        this.model = model;
        this.tools = tools;
        this.properties = properties;
        this.limits = properties.limits();
        this.json = json;
        this.clock = clock;
        this.deadline = clock.instant().plus(properties.maxDuration());
        this.evidence = new EvidenceCollector(id, gateway, limits, json, clock, deadline, recorder);
        this.runbook = strategy == Strategy.AGENT && briefing.runbook() != null
                ? new RunbookProgress(briefing.runbook(), evidence, recorder, json) : null;
    }

    InvestigationResult run() {
        evidence.checkSources();
        // Without any tool a model could only guess, and that would cost money.
        if (evidence.nothingAnswers()) return inconclusive(NO_TOOL);
        messages.add(new SystemMessage(Prompts.system(strategy, runbook != null, properties)));
        messages.add(new UserMessage(opening()));
        if (evidence.nothingAnswers()) return inconclusive(NO_TOOL);
        return converse();
    }

    /** The first message: everything that is known before the model is asked for the first time. */
    private String opening() {
        var text = new StringBuilder("Alert:\n").append(alert.describe());
        if (!evidence.down().isEmpty()) {
            text.append("\n\nThis investigation is degraded. These sources do not answer, and their tools are not offered: ")
                    .append(String.join(", ", evidence.down())).append(". What they would have shown is unknown.");
        }
        advise(text, "EARLIER_ROUNDS", "Already tried for this incident, without success:", briefing.describeRounds());
        advise(text, "KNOWN_INCIDENTS", "Causes of this alert in the past, confirmed by a person:", briefing.describeKnown());
        advise(text, "LESSONS", "Earlier mistakes on this alert, confirmed by a person:", briefing.mistakes());
        if (runbook != null) return text.append("\n\n").append(runbook.begin(briefing.knownFaultTypes())).toString();
        for (ToolCheck check : strategy.fixedCalls(properties.checks(), alert, useKnowledge)) {
            text.append("\n\n").append(evidence.collect(check.tool(), check.args()));
        }
        return text.toString();
    }

    private void advise(StringBuilder opening, String kind, String title, String text) {
        if (text.isEmpty()) return;
        opening.append("\n\n").append(title).append("\n").append(text);
        recorder.step(kind, "recall", null, title, text, 0);
    }

    /** The loop. */
    private InvestigationResult converse() {
        var readTools = strategy == Strategy.AGENT ? tools.readTools(useKnowledge, evidence.down()) : List.<ToolSpec>of();
        var offered = tools.offer(readTools, runbook != null);
        boolean reminded = false;
        boolean warned = false;
        // Tool calls that never run don't count towards the tool limit, so turns need a limit of their own.
        for (int turn = 0; turn < limits.maxToolCalls() + limits.extraTurns(); turn++) {
            String limit = strategy == Strategy.AGENT ? limitReached() : null;
            // The tool list is the start of every request, so changing it makes the provider's cache useless. The
            // model is therefore told to stop first, and loses the other tools only if it doesn't listen.
            boolean lastChance = warned;
            if (limit != null && !warned) {
                warned = true;
                messages.add(new UserMessage("You have reached the " + limit
                        + " limit. Call submit_diagnosis now, using only what you have."));
            }

            var calls = ask(lastChance ? List.of(tools.submit()) : offered).message().getToolCalls();
            if (calls.isEmpty()) {
                if (lastChance || reminded) return inconclusive("The model ended without submitting a diagnosis");
                reminded = true;
                messages.add(new UserMessage("Reply with a tool call. Call submit_diagnosis if you are finished."));
                continue;
            }
            var responses = new ArrayList<ToolResponse>();
            for (ToolCall call : calls) {
                if (call.name().equals(InvestigationTools.SUBMIT)) {
                    var diagnosis = accept(call.arguments());
                    if (diagnosis != null) return finish(diagnosis);
                    if (rejections > limits.maxRejections() || lastChance) return inconclusive("Rejected: " + lastProblem);
                    responses.add(new ToolResponse(call.id(), call.name(), "Rejected: " + lastProblem + ". Correct it"
                            + (stepsLeft() ? "." : ", or submit INSUFFICIENT_EVIDENCE.")));
                } else {
                    responses.add(new ToolResponse(call.id(), call.name(), warned ? NOT_RUN : answer(call, readTools)));
                }
            }
            if (lastChance) break;
            messages.add(ToolResponseMessage.builder().responses(responses).build());
        }
        return inconclusive("The model did not submit a diagnosis within its limits");
    }

    /** One call to the model. Its reply becomes part of the conversation. */
    private ModelReply ask(List<ToolSpec> offered) {
        long start = System.nanoTime();
        ModelReply reply = model.ask(messages, offered);
        tokens = tokens.plus(reply.tokens());
        recorder.used(reply.tokens());
        messages.add(reply.message());
        // Analytics reads the token counts from this text.
        recorder.step("MODEL_CALL", properties.model().name(), null,
                "%d messages, %d input tokens (%d from the cache), %d output tokens".formatted(messages.size() - 1,
                        reply.tokens().input(), reply.tokens().cacheRead(), reply.tokens().output()),
                json.writeValueAsString(Map.of(
                        "text", reply.message().getText() == null ? "" : reply.message().getText(),
                        "toolCalls", reply.message().getToolCalls())),
                (System.nanoTime() - start) / 1_000_000);
        return reply;
    }

    /** Runs one tool call of the model and returns what the model gets to read. */
    private String answer(ToolCall call, List<ToolSpec> readTools) {
        boolean step = runbook != null && call.name().equals(InvestigationTools.RUN_STEP);
        if (!step && readTools.stream().noneMatch(tool -> tool.name().equals(call.name()))) {
            return "There is no tool named " + call.name() + ".";
        }
        // One reply can ask for several calls at once, so the limit applies here too.
        if (evidence.noCallsLeft()) return NOT_RUN;
        try {
            String arguments = call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments();
            var args = json.readValue(arguments, new TypeReference<Map<String, Object>>() { });
            // For the person who watches. The tool itself never sees it.
            if (args.remove(InvestigationTools.WHY) instanceof String why && !why.isBlank()) {
                recorder.step("THOUGHT", call.name(), null, "",
                        why.length() > MAX_THOUGHT ? why.substring(0, MAX_THOUGHT) + "..." : why.strip(), 0);
            }
            return step ? runbook.next(args) : evidence.collect(call.name(), args);
        } catch (JacksonException e) {
            return "The arguments are not valid JSON: " + e.getOriginalMessage();
        }
    }

    /** Returns the diagnosis if it passes the check, otherwise null with {@link #lastProblem} set. */
    private Diagnosis accept(String arguments) {
        Diagnosis diagnosis = null;
        try {
            diagnosis = json.readValue(arguments, Diagnosis.class);
            lastProblem = problemOf(diagnosis);
            // Not a wrong answer, only too early, so it doesn't count as a rejection. At a limit it is allowed.
            if (lastProblem.isEmpty() && diagnosis.status() != DiagnosisStatus.DIAGNOSED && stepsLeft() && limitReached() == null) {
                lastProblem = "these runbook steps have not been run yet: " + runbook.describeStepsLeft();
                recorder.step("EVIDENCE_CHECK", InvestigationTools.SUBMIT, null, arguments, lastProblem, 0);
                return null;
            }
        } catch (JacksonException e) {
            lastProblem = "the diagnosis does not match the schema: " + e.getOriginalMessage();
        }
        recorder.step("EVIDENCE_CHECK", InvestigationTools.SUBMIT, null, arguments, lastProblem.isEmpty() ? "accepted" : lastProblem, 0);
        if (lastProblem.isEmpty()) return diagnosis;
        rejections++;
        return null;
    }

    /** Empty if the diagnosis can be accepted. */
    private String problemOf(Diagnosis diagnosis) {
        var problems = EvidenceCheck.problems(diagnosis, evidence.results(), properties.system());
        if (!problems.isEmpty()) return String.join("; ", problems);
        if (briefing.alreadyTried(diagnosis.proposedAction())) {
            return "this exact action was tried in an earlier round and didn't help";
        }
        if (diagnosis.status() == DiagnosisStatus.NO_FAULT && !evidence.down().isEmpty()) {
            return "NO_FAULT is not possible, because these did not answer: " + String.join(", ", evidence.down());
        }
        return "";
    }

    private boolean stepsLeft() {
        return runbook != null && runbook.hasStepsLeft();
    }

    /** The name of the limit that is reached, or null. */
    private String limitReached() {
        if (evidence.noCallsLeft()) return "tool call";
        if (tokens.total() >= limits.maxTokens()) return "token";
        if (clock.instant().isAfter(deadline)) return "time";
        return null;
    }

    private InvestigationResult finish(Diagnosis diagnosis) {
        return result(diagnosis, null);
    }

    private InvestigationResult inconclusive(String reason) {
        return result(Diagnosis.inconclusive(reason), reason);
    }

    private InvestigationResult result(Diagnosis diagnosis, String problem) {
        return new InvestigationResult(diagnosis.withNotChecked(List.copyOf(evidence.down())), problem, tokens, evidence.calls());
    }
}
