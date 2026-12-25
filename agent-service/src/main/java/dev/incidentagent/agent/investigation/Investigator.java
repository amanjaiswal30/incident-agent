package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.config.Limits;
import dev.incidentagent.agent.config.Runbook;
import dev.incidentagent.agent.config.ToolCheck;
import dev.incidentagent.agent.followup.FollowUps;
import dev.incidentagent.agent.llm.ModelClient;
import dev.incidentagent.agent.llm.ModelReply;
import dev.incidentagent.agent.llm.Tokens;
import dev.incidentagent.agent.llm.ToolSpec;
import dev.incidentagent.agent.source.Source;
import dev.incidentagent.agent.source.SourceReport;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.Unavailable;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The investigation loop: ask the model, run what it asks for, repeat until it submits a diagnosis. */
@Component
public class Investigator {

    private static final String SUBMIT = "submit_diagnosis";
    private static final String RUN_STEP = "run_step";
    private static final String WHY = "why";
    private static final ToolSpec RUN_STEP_TOOL = new ToolSpec(RUN_STEP, "Run the checks of one runbook step.", """
            {"type": "object", "properties": {"step": {"type": "integer",
              "description": "Step number. Leave it out for the next step that hasn't been run"}}}""");
    /** For the agent itself, after an action. An investigation knows that the alert is firing. */
    private static final String CHECK_ALERT = FollowUps.CHECK_ALERT;
    private static final String NO_TOOL = "No tool answered, so nothing could be checked";
    private static final String NOT_RUN = "Not run: a limit is reached. Call submit_diagnosis.";

    private final ModelClient model;
    private final ToolBox tools;
    private final AgentProperties properties;
    private final Limits limits;
    private final ToolSpec submitTool;
    private final JsonMapper json;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public Investigator(ModelClient model, ToolBox tools, AgentProperties properties, JsonMapper json) {
        this(model, tools, properties, json, Clock.systemUTC());
    }

    public Investigator(ModelClient model, ToolBox tools, AgentProperties properties, JsonMapper json, Clock clock) {
        this.model = model;
        this.tools = tools;
        this.properties = properties;
        this.limits = properties.limits();
        this.submitTool = new ToolSpec(SUBMIT, "Finish the investigation with a conclusion.",
                properties.system().diagnosisSchema());
        this.json = json;
        this.clock = clock;
    }

    public InvestigationResult investigate(String id, Alert alert, Strategy strategy, boolean useKnowledge, Briefing briefing,
            Recorder recorder) {
        return new Run(id, alert, strategy, useKnowledge, briefing, recorder).run();
    }

    /** The state of one investigation. */
    private class Run {

        private final Alert alert;
        private final Strategy strategy;
        private final boolean useKnowledge;
        private final Briefing briefing;
        /** Null if there is none, or if this strategy doesn't use it. */
        private final Runbook runbook;
        private final Set<Integer> stepsRun = new TreeSet<>();
        /** Evidence ID of each check, so a check that two steps share runs once. */
        private final Map<ToolCheck, String> checksRun = new HashMap<>();
        /** Sources that didn't answer, in the order they were noticed. */
        private final Set<String> down = new LinkedHashSet<>();
        private boolean everythingDown;
        private final Recorder recorder;
        private final Map<String, Object> meta;
        private final Instant deadline = clock.instant().plus(properties.maxDuration());
        private final Map<String, ToolOutput> results = new LinkedHashMap<>();
        private final List<Message> messages = new ArrayList<>();
        private Tokens tokens = Tokens.NONE;
        private int toolCalls;
        private int rejections;
        private String lastProblem;

        Run(String id, Alert alert, Strategy strategy, boolean useKnowledge, Briefing briefing, Recorder recorder) {
            this.alert = alert;
            this.strategy = strategy;
            this.useKnowledge = useKnowledge;
            this.briefing = briefing;
            this.runbook = strategy == Strategy.AGENT ? briefing.runbook() : null;
            this.recorder = recorder;
            this.meta = Map.of("investigationId", id);
        }

        /** So that it is clear from the first second what this investigation can't see. */
        private void checkSources() {
            long start = System.nanoTime();
            var report = SourceReport.ask(tools);
            everythingDown = report.nothingAnswers();
            down.addAll(everythingDown ? Source.ALL : report.down().keySet());
            recorder.step("SOURCE_CHECK", down.isEmpty() ? "before the start" : "DEGRADED", null, SourceReport.TOOL, report.describe(), millisSince(start));
            recorder.sources(report);
            recorder.degraded(down);
        }

        InvestigationResult run() {
            checkSources();
            // Without any tool a model could only guess, and that would cost money.
            if (everythingDown) return inconclusive(NO_TOOL);
            messages.add(new SystemMessage(Prompts.system(strategy, runbook != null, properties)));
            var opening = new StringBuilder("Alert:\n").append(alert.describe());
            if (!down.isEmpty()) {
                opening.append("\n\nThis investigation is degraded. These sources do not answer, and their tools are not offered: ")
                        .append(String.join(", ", down)).append(". What they would have shown is unknown.");
            }
            tell(opening, "EARLIER_ROUNDS", "Already tried for this incident, without success:", briefing.describeRounds());
            tell(opening, "KNOWN_INCIDENTS", "Causes of this alert in the past, confirmed by a person:", briefing.describeKnown());
            tell(opening, "LESSONS", "Earlier mistakes on this alert, confirmed by a person:", briefing.mistakes());
            if (runbook != null) {
                opening.append("\n\n").append(runbook.outline());
                opening.append("\n\n").append(runStep(runbook.startFor(briefing.known())));
            } else {
                for (ToolCheck call : strategy.fixedCalls(properties.checks(), alert, useKnowledge)) {
                    opening.append("\n\n").append(execute(call.tool(), call.args()));
                }
            }
            messages.add(new UserMessage(opening.toString()));
            if (everythingDown) return inconclusive(NO_TOOL);

            var readTools = strategy == Strategy.AGENT ? readTools() : List.<ToolSpec>of();
            var offered = with((runbook == null ? readTools : with(readTools, RUN_STEP_TOOL)).stream().map(Investigator.this::withReason).toList(), submitTool);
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

                ModelReply reply = ask(lastChance ? List.of(submitTool) : offered);
                var calls = reply.message().getToolCalls();
                if (calls.isEmpty()) {
                    if (lastChance || reminded) return inconclusive("The model ended without submitting a diagnosis");
                    reminded = true;
                    messages.add(new UserMessage("Reply with a tool call. Call submit_diagnosis if you are finished."));
                    continue;
                }
                var responses = new ArrayList<ToolResponse>();
                for (ToolCall call : calls) {
                    if (call.name().equals(SUBMIT)) {
                        var diagnosis = accept(call.arguments());
                        if (diagnosis != null) return finish(diagnosis);
                        if (rejections > limits.maxRejections() || lastChance) return inconclusive("Rejected: " + lastProblem);
                        responses.add(new ToolResponse(call.id(), call.name(), "Rejected: " + lastProblem
                                + ". Correct it" + (stepsLeft().isEmpty() ? ", or submit INSUFFICIENT_EVIDENCE." : ".")));
                    } else {
                        responses.add(new ToolResponse(call.id(), call.name(), warned ? NOT_RUN : answer(call, readTools)));
                    }
                }
                if (lastChance) break;
                messages.add(ToolResponseMessage.builder().responses(responses).build());
            }
            return inconclusive("The model did not submit a diagnosis within its limits");
        }

        private void tell(StringBuilder opening, String kind, String title, String text) {
            if (text.isEmpty()) return;
            opening.append("\n\n").append(title).append("\n").append(text);
            recorder.step(kind, "recall", null, title, text, 0);
        }

        /** Steps that haven't been run, counted from 0. */
        private List<Integer> stepsLeft() {
            if (runbook == null) return List.of();
            return IntStream.range(0, runbook.steps().size()).boxed().filter(step -> !stepsRun.contains(step)).toList();
        }

        /** Runs the checks of a step without asking: they only read. */
        private String runStep(int index) {
            var step = runbook.steps().get(index);
            stepsRun.add(index);
            recorder.step("RUNBOOK", "step " + (index + 1), null, step.name(), step.lookFor().strip(), 0);
            var text = new StringBuilder("Runbook step %d: %s\nHow to read it: %s".formatted(index + 1, step.name(), step.lookFor().strip()));
            if (!step.action().isEmpty()) text.append("\nUsual action: ").append(step.action());
            for (ToolCheck check : step.checks()) {
                text.append("\n\n");
                String earlier = checksRun.get(check);
                if (earlier != null) {
                    text.append("%s %s was run before, see [%s].".formatted(check.tool(), json.writeValueAsString(check.args()), earlier));
                } else if (toolCalls >= limits.maxToolCalls()) {
                    text.append(check.tool()).append(": ").append(NOT_RUN);
                } else {
                    String id = "E" + (results.size() + 1);
                    text.append(execute(check.tool(), check.args()));
                    if (!down.contains(Source.of(check.tool()))) checksRun.put(check, id);
                }
            }
            return text.append(stepsLeft().isEmpty() ? "\n\nEvery step has been run."
                    : "\n\nSteps left: " + stepNumbers()).toString();
        }

        private String stepNumbers() {
            return stepsLeft().stream().map(step -> String.valueOf(step + 1)).collect(Collectors.joining(", "));
        }

        private String nextStep(Map<String, Object> args) {
            if (stepsLeft().isEmpty()) return "Every step has been run.";
            int index = stepsLeft().get(0);
            if (args.get("step") instanceof Number number) index = number.intValue() - 1;
            if (index < 0 || index >= runbook.steps().size()) return "There is no such step. Steps left: " + stepNumbers();
            if (stepsRun.contains(index)) return "Step %d has been run already. Steps left: %s".formatted(index + 1, stepNumbers());
            return runStep(index);
        }

        private ModelReply ask(List<ToolSpec> offered) {
            long start = System.nanoTime();
            ModelReply reply = model.ask(messages, offered);
            tokens = tokens.plus(reply.tokens());
            recorder.used(reply.tokens());
            messages.add(reply.message());
            recorder.step("MODEL_CALL", properties.model().name(), null,
                    "%d messages, %d input tokens (%d from the cache), %d output tokens".formatted(messages.size() - 1,
                            reply.tokens().input(), reply.tokens().cacheRead(), reply.tokens().output()),
                    json.writeValueAsString(Map.of(
                            "text", reply.message().getText() == null ? "" : reply.message().getText(),
                            "toolCalls", reply.message().getToolCalls())),
                    millisSince(start));
            return reply;
        }

        private String answer(ToolCall call, List<ToolSpec> offered) {
            boolean step = runbook != null && call.name().equals(RUN_STEP);
            if (!step && offered.stream().noneMatch(tool -> tool.name().equals(call.name()))) {
                return "There is no tool named " + call.name() + ".";
            }
            // One reply can ask for several calls at once, so the limit applies here too.
            if (toolCalls >= limits.maxToolCalls()) return NOT_RUN;
            try {
                String arguments = call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments();
                var args = json.readValue(arguments, new TypeReference<Map<String, Object>>() { });
                // For the person who watches. The tool itself never sees it.
                if (args.remove(WHY) instanceof String why && !why.isBlank()) {
                    recorder.step("THOUGHT", call.name(), null, "", why.length() > 500 ? why.substring(0, 500) + "..." : why.strip(), 0);
                }
                return step ? nextStep(args) : execute(call.name(), args);
            } catch (JacksonException e) {
                return "The arguments are not valid JSON: " + e.getOriginalMessage();
            }
        }

        private String ask(String tool, Map<String, Object> args) {
            try {
                var result = tools.call(tool, args, meta);
                return (result.isError() && !Unavailable.is(result.text()) ? "ERROR: " : "") + result.text();
            } catch (ToolCallException e) {
                return Unavailable.answer(Unavailable.TOOLS_SERVER, "Neither did the gateway. " + e.getMessage());
            }
        }

        /** Runs a read tool and files the result under a new evidence ID. */
        private String execute(String tool, Map<String, Object> args) {
            String source = Source.of(tool);
            if (everythingDown || down.contains(source)) {
                down.add(source);
                return "%s was not asked again, because %s did not answer before.".formatted(tool, everythingDown ? "the tools server" : source);
            }
            toolCalls++;
            String evidenceId = "E" + (results.size() + 1);
            long start = System.nanoTime();
            String text = ask(tool, args);
            // Reading twice does no harm, and many failures last only a moment.
            for (int i = 0; i < limits.toolRetries() && Unavailable.is(text) && clock.instant().isBefore(deadline); i++) {
                text = ask(tool, args);
            }
            if (Unavailable.is(text)) {
                down.add(source);
                everythingDown |= Unavailable.isEverything(text);
                recorder.degraded(down);
            }
            if (text.length() > limits.maxResultLength()) {
                text = text.substring(0, limits.maxResultLength())
                        + "\n[cut: %d more characters]".formatted(text.length() - limits.maxResultLength());
            }
            // Only what the model was shown counts as evidence.
            results.put(evidenceId, new ToolOutput(tool, text));
            String arguments = json.writeValueAsString(args);
            recorder.step("TOOL_CALL", tool, evidenceId, arguments, text, millisSince(start));
            return "[%s] %s %s\n%s".formatted(evidenceId, tool, arguments, text);
        }

        /** Returns the diagnosis if it passes the check, otherwise null with {@link #lastProblem} set. */
        private Diagnosis accept(String arguments) {
            Diagnosis diagnosis = null;
            try {
                diagnosis = json.readValue(arguments, Diagnosis.class);
                lastProblem = String.join("; ", EvidenceCheck.problems(diagnosis, results, properties.system()));
                if (lastProblem.isEmpty() && briefing.alreadyTried(diagnosis.proposedAction())) {
                    lastProblem = "this exact action was tried in an earlier round and didn't help";
                }
                if (lastProblem.isEmpty() && diagnosis.status() == DiagnosisStatus.NO_FAULT && !down.isEmpty()) {
                    lastProblem = "NO_FAULT is not possible, because these did not answer: " + String.join(", ", down);
                }
                // Not a wrong answer, only too early, so it doesn't count as a rejection. At a limit it is allowed.
                if (lastProblem.isEmpty() && diagnosis.status() != DiagnosisStatus.DIAGNOSED && !stepsLeft().isEmpty()
                        && limitReached() == null) {
                    lastProblem = "these runbook steps have not been run yet: " + stepNumbers();
                    recorder.step("EVIDENCE_CHECK", SUBMIT, null, arguments, lastProblem, 0);
                    return null;
                }
            } catch (JacksonException e) {
                lastProblem = "the diagnosis does not match the schema: " + e.getOriginalMessage();
            }
            recorder.step("EVIDENCE_CHECK", SUBMIT, null, arguments,
                    lastProblem.isEmpty() ? "accepted" : lastProblem, 0);
            if (lastProblem.isEmpty()) return diagnosis;
            rejections++;
            return null;
        }

        private String limitReached() {
            if (toolCalls >= limits.maxToolCalls()) return "tool call";
            if (tokens.total() >= limits.maxTokens()) return "token";
            if (clock.instant().isAfter(deadline)) return "time";
            return null;
        }

        private List<ToolSpec> readTools() {
            return tools.list().stream()
                    .filter(tool -> tool.annotations() != null
                            && Boolean.TRUE.equals(tool.annotations().readOnlyHint()))
                    .filter(tool -> !tool.name().equals(CHECK_ALERT) && !tool.name().equals(SourceReport.TOOL))
                    .filter(tool -> !down.contains(Source.of(tool.name())))
                    .filter(tool -> useKnowledge || !tool.name().equals("search_knowledge"))
                    // A fixed order, because the provider can only reuse a start that is identical.
                    .sorted(Comparator.comparing(Tool::name))
                    .map(tool -> new ToolSpec(tool.name(), tool.description(),
                            json.writeValueAsString(tool.inputSchema())))
                    .toList();
        }

        private InvestigationResult finish(Diagnosis diagnosis) {
            return new InvestigationResult(diagnosis.withNotChecked(List.copyOf(down)), null, tokens, toolCalls);
        }

        private InvestigationResult inconclusive(String reason) {
            return new InvestigationResult(Diagnosis.inconclusive(reason).withNotChecked(List.copyOf(down)), reason, tokens, toolCalls);
        }
    }

    /** Adds a field for the reason to a tool's form. A model that has to fill it in says why far more reliably than one that is asked to. */
    private ToolSpec withReason(ToolSpec tool) {
        var schema = json.readValue(tool.inputSchema(), new TypeReference<LinkedHashMap<String, Object>>() { });
        var fields = new LinkedHashMap<String, Object>();
        fields.put(WHY, Map.of("type", "string", "description",
                "One or two short sentences for the person who watches: what the results so far show, and what this call should settle"));
        if (schema.get("properties") instanceof Map<?, ?> own) own.forEach((name, field) -> fields.put(String.valueOf(name), field));
        var required = new ArrayList<Object>(List.of(WHY));
        if (schema.get("required") instanceof List<?> own) required.addAll(own);
        schema.put("properties", fields);
        schema.put("required", required);
        return new ToolSpec(tool.name(), tool.description(), json.writeValueAsString(schema));
    }

    private static List<ToolSpec> with(List<ToolSpec> tools, ToolSpec extra) {
        var all = new ArrayList<>(tools);
        all.add(extra);
        return all;
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
