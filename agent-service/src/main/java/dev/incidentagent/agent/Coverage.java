package dev.incidentagent.agent;

import dev.incidentagent.agent.InvestigationStore.Step;
import dev.incidentagent.mcp.Unavailable;
import java.util.ArrayList;
import java.util.List;

/**
 * What an investigation looked at, made from its steps.
 *
 * @param notAsked sources that no check used
 */
record Coverage(List<Check> checks, List<String> notAsked) {

    /**
     * @param reason   the runbook question that led to this check, or what the model said; empty if it said nothing
     * @param answered false if the source didn't respond
     * @param result   the beginning of the answer
     */
    record Check(String evidenceId, String source, String tool, String arguments, String reason, boolean answered,
            String result, int latencyMs) {
    }

    private static final int MAX_RESULT = 160;

    static Coverage of(List<Step> steps) {
        var checks = new ArrayList<Check>();
        String reason = "";
        for (Step step : steps) {
            switch (step.kind()) {
                case "RUNBOOK" -> reason = step.request();
                case "THOUGHT" -> reason = step.response();
                // Whatever follows a reply of the model was its own choice, until the next runbook step.
                case "MODEL_CALL" -> reason = "";
                case "TOOL_CALL" -> {
                    String text = step.response() == null ? "" : step.response().strip().replaceAll("\\s+", " ");
                    checks.add(new Check(step.evidenceId(), Source.of(step.name()), step.name(), step.request(), reason,
                            !Unavailable.is(text), text.length() <= MAX_RESULT ? text : text.substring(0, MAX_RESULT) + "...",
                            step.latencyMs()));
                }
                default -> { }
            }
        }
        var asked = checks.stream().map(Check::source).toList();
        return new Coverage(checks, Source.ALL.stream().filter(source -> !asked.contains(source)).toList());
    }
}
