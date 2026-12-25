package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.Runbook;
import dev.incidentagent.agent.config.ToolCheck;
import dev.incidentagent.agent.source.Source;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import tools.jackson.databind.json.JsonMapper;

/** Runs the steps of a runbook for one investigation and knows which are left. Steps are counted from 0 here, from 1 in texts. */
class RunbookProgress {

    private final Runbook runbook;
    private final EvidenceCollector evidence;
    private final Recorder recorder;
    private final JsonMapper json;
    private final Set<Integer> stepsRun = new TreeSet<>();
    /** Evidence ID of each check, so a check that two steps share runs once. */
    private final Map<ToolCheck, String> checksRun = new HashMap<>();

    RunbookProgress(Runbook runbook, EvidenceCollector evidence, Recorder recorder, JsonMapper json) {
        this.runbook = runbook;
        this.evidence = evidence;
        this.recorder = recorder;
        this.json = json;
    }

    /** The names of all steps and the results of the first one. */
    String begin(List<String> knownFaultTypes) {
        return runbook.outline() + "\n\n" + run(runbook.startFor(knownFaultTypes));
    }

    /** Runs the step the model asked for, or the next one if it named none. */
    String next(Map<String, Object> args) {
        var left = stepsLeft();
        if (left.isEmpty()) return "Every step has been run.";
        int index = args.get("step") instanceof Number number ? number.intValue() - 1 : left.get(0);
        if (index < 0 || index >= runbook.steps().size()) return "There is no such step. Steps left: " + describeStepsLeft();
        if (stepsRun.contains(index)) {
            return "Step %d has been run already. Steps left: %s".formatted(index + 1, describeStepsLeft());
        }
        return run(index);
    }

    boolean hasStepsLeft() {
        return !stepsLeft().isEmpty();
    }

    String describeStepsLeft() {
        return stepsLeft().stream().map(step -> String.valueOf(step + 1)).collect(Collectors.joining(", "));
    }

    private List<Integer> stepsLeft() {
        return IntStream.range(0, runbook.steps().size()).boxed().filter(step -> !stepsRun.contains(step)).toList();
    }

    /** Runs the checks of a step without asking a person: they only read. */
    private String run(int index) {
        var step = runbook.steps().get(index);
        stepsRun.add(index);
        String lookFor = step.lookFor().strip();
        recorder.step("RUNBOOK", "step " + (index + 1), null, step.name(), lookFor, 0);
        var text = new StringBuilder("Runbook step %d: %s\nHow to read it: %s".formatted(index + 1, step.name(), lookFor));
        if (!step.action().isEmpty()) text.append("\nUsual action: ").append(step.action());
        for (ToolCheck check : step.checks()) text.append("\n\n").append(run(check));
        return text.append(hasStepsLeft() ? "\n\nSteps left: " + describeStepsLeft() : "\n\nEvery step has been run.").toString();
    }

    private String run(ToolCheck check) {
        String earlier = checksRun.get(check);
        if (earlier != null) {
            return "%s %s was run before, see [%s].".formatted(check.tool(), json.writeValueAsString(check.args()), earlier);
        }
        if (evidence.noCallsLeft()) return check.tool() + ": " + InvestigationRun.NOT_RUN;
        String id = evidence.nextId();
        String result = evidence.collect(check.tool(), check.args());
        if (!evidence.down().contains(Source.of(check.tool()))) checksRun.put(check, id);
        return result;
    }
}
