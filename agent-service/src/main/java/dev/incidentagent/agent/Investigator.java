package dev.incidentagent.agent;

import dev.incidentagent.agent.AgentProperties.Call;
import dev.incidentagent.agent.AgentProperties.Limits;
import dev.incidentagent.agent.ModelClient.Reply;
import dev.incidentagent.agent.ModelClient.ToolSpec;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
class Investigator {

    record Outcome(Diagnosis diagnosis, String problem, Tokens tokens, int toolCalls) {
    }

    private static final String SUBMIT = "submit_diagnosis";
    private static final String NOT_RUN = "Not run: a limit is reached. Call submit_diagnosis.";

    private final ModelClient model;
    private final ToolBox tools;
    private final AgentProperties properties;
    private final Limits limits;
    private final ToolSpec submitTool;
    private final JsonMapper json;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    Investigator(ModelClient model, ToolBox tools, AgentProperties properties, JsonMapper json) {
        this(model, tools, properties, json, Clock.systemUTC());
    }

    Investigator(ModelClient model, ToolBox tools, AgentProperties properties, JsonMapper json, Clock clock) {
        this.model = model;
        this.tools = tools;
        this.properties = properties;
        this.limits = properties.limits();
        this.submitTool = new ToolSpec(SUBMIT, "Finish the investigation with a conclusion.",
                properties.system().diagnosisSchema());
        this.json = json;
        this.clock = clock;
    }

    Outcome investigate(String id, Alert alert, Strategy strategy, boolean useKnowledge, String lessons,
            Recorder recorder) {
        return new Run(id, alert, strategy, useKnowledge, lessons, recorder).run();
    }

    /** The state of one investigation. */
    private class Run {

        private final Alert alert;
        private final Strategy strategy;
        private final boolean useKnowledge;
        private final String lessons;
        private final Recorder recorder;
        private final Map<String, Object> meta;
        private final Instant deadline = clock.instant().plus(properties.maxDuration());
        private final Map<String, EvidenceCheck.Result> results = new LinkedHashMap<>();
        private final List<Message> messages = new ArrayList<>();
        private Tokens tokens = Tokens.NONE;
        private int toolCalls;
        private int rejections;
        private String lastProblem;

        Run(String id, Alert alert, Strategy strategy, boolean useKnowledge, String lessons, Recorder recorder) {
            this.alert = alert;
            this.strategy = strategy;
            this.useKnowledge = useKnowledge;
            this.lessons = lessons;
            this.recorder = recorder;
            this.meta = Map.of("investigationId", id);
        }

        Outcome run() {
            messages.add(new SystemMessage(Prompts.system(strategy, properties)));
            var opening = new StringBuilder("Alert:\n").append(alert.describe());
            if (!lessons.isEmpty()) {
                opening.append("\n\nEarlier mistakes on this alert, confirmed by a person:\n").append(lessons);
                recorder.step("LESSONS", "recall", null, "earlier mistakes on this alert", lessons, 0);
            }
            for (Call call : strategy.fixedCalls(properties.checks(), alert, useKnowledge)) {
                opening.append("\n\n").append(execute(call.tool(), call.args()));
            }
            messages.add(new UserMessage(opening.toString()));

            var readTools = strategy == Strategy.AGENT ? readTools() : List.<ToolSpec>of();
            var offered = with(readTools, submitTool);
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

                Reply reply = ask(lastChance ? List.of(submitTool) : offered);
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
                                + ". Correct it, or submit INSUFFICIENT_EVIDENCE."));
                    } else {
                        responses.add(new ToolResponse(call.id(), call.name(), warned ? NOT_RUN : answer(call, readTools)));
                    }
                }
                if (lastChance) break;
                messages.add(ToolResponseMessage.builder().responses(responses).build());
            }
            return inconclusive("The model did not submit a diagnosis within its limits");
        }

        private Reply ask(List<ToolSpec> offered) {
            long start = System.nanoTime();
            Reply reply = model.ask(messages, offered);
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
            if (offered.stream().noneMatch(tool -> tool.name().equals(call.name()))) {
                return "There is no tool named " + call.name() + ".";
            }
            // One reply can ask for several calls at once, so the limit applies here too.
            if (toolCalls >= limits.maxToolCalls()) return NOT_RUN;
            try {
                String arguments = call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments();
                return execute(call.name(), json.readValue(arguments, new TypeReference<Map<String, Object>>() { }));
            } catch (JacksonException e) {
                return "The arguments are not valid JSON: " + e.getOriginalMessage();
            }
        }

        /** Runs a read tool and files the result under a new evidence ID. */
        private String execute(String tool, Map<String, Object> args) {
            toolCalls++;
            String evidenceId = "E" + (results.size() + 1);
            long start = System.nanoTime();
            String text;
            try {
                var result = tools.call(tool, args, meta);
                text = (result.isError() ? "ERROR: " : "") + result.text();
            } catch (ToolCallException e) {
                text = "ERROR: the tool did not answer. " + e.getMessage();
            }
            if (text.length() > limits.maxResultLength()) {
                text = text.substring(0, limits.maxResultLength())
                        + "\n[cut: %d more characters]".formatted(text.length() - limits.maxResultLength());
            }
            // Only what the model was shown counts as evidence.
            results.put(evidenceId, new EvidenceCheck.Result(tool, text));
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
                    .filter(tool -> useKnowledge || !tool.name().equals("search_knowledge"))
                    // A fixed order, because the provider can only reuse a start that is identical.
                    .sorted(Comparator.comparing(Tool::name))
                    .map(tool -> new ToolSpec(tool.name(), tool.description(),
                            json.writeValueAsString(tool.inputSchema())))
                    .toList();
        }

        private Outcome finish(Diagnosis diagnosis) {
            return new Outcome(diagnosis, null, tokens, toolCalls);
        }

        private Outcome inconclusive(String reason) {
            return new Outcome(Diagnosis.inconclusive(reason), reason, tokens, toolCalls);
        }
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
