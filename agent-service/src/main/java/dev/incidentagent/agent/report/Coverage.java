package dev.incidentagent.agent.report;

import dev.incidentagent.agent.source.Source;
import dev.incidentagent.agent.store.InvestigationStep;
import dev.incidentagent.mcp.Unavailable;
import java.util.ArrayList;
import java.util.List;

/**
 * What an investigation looked at, made from its steps.
 *
 * @param notAsked sources that no check used
 */
public record Coverage(List<CoverageCheck> checks, List<String> notAsked) {

    private static final int MAX_RESULT = 160;

    public static Coverage of(List<InvestigationStep> steps) {
        var checks = new ArrayList<CoverageCheck>();
        String reason = "";
        for (InvestigationStep step : steps) {
            switch (step.kind()) {
                case "RUNBOOK" -> reason = step.request();
                case "THOUGHT" -> reason = step.response();
                // Whatever follows a reply of the model was its own choice, until the next runbook step.
                case "MODEL_CALL" -> reason = "";
                case "TOOL_CALL" -> {
                    String text = step.response() == null ? "" : step.response().strip().replaceAll("\\s+", " ");
                    checks.add(new CoverageCheck(step.evidenceId(), Source.of(step.name()), step.name(), step.request(), reason,
                            !Unavailable.is(text), text.length() <= MAX_RESULT ? text : text.substring(0, MAX_RESULT) + "...",
                            step.latencyMs()));
                }
                default -> { }
            }
        }
        var asked = checks.stream().map(CoverageCheck::source).toList();
        return new Coverage(checks, Source.ALL.stream().filter(source -> !asked.contains(source)).toList());
    }
}
