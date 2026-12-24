package dev.incidentagent.agent;

import dev.incidentagent.agent.Diagnosis.Action;
import dev.incidentagent.agent.Diagnosis.Status;
import dev.incidentagent.mcp.Unavailable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Checks a diagnosis in code. This proves that quoted evidence is real. It does not prove that the
 * evidence supports the conclusion; only the evaluation measures that.
 */
final class EvidenceCheck {

    record Result(String tool, String text) {
    }

    private static final int MIN_QUOTE_LENGTH = 6;

    private EvidenceCheck() {
    }

    /** Returns the problems found, empty if there are none. */
    static List<String> problems(Diagnosis diagnosis, Map<String, Result> results, SystemProfile system) {
        var problems = new ArrayList<String>();
        if (diagnosis.status() == null) return List.of("status is missing");
        if (diagnosis.status() == Status.INSUFFICIENT_EVIDENCE) return List.of();

        if (diagnosis.evidence().isEmpty()) problems.add("at least one piece of evidence is required");
        for (var evidence : diagnosis.evidence()) {
            var result = results.get(evidence.id());
            String quote = evidence.quote() == null ? "" : normalize(evidence.quote());
            if (result == null) {
                problems.add("there is no result with ID " + evidence.id());
            } else if (result.tool().equals("search_knowledge")) {
                problems.add(evidence.id() + " is a runbook, which is advice and not evidence");
            } else if (Unavailable.is(result.text())) {
                problems.add(evidence.id() + " is not evidence, because the source did not answer");
            } else if (quote.length() < MIN_QUOTE_LENGTH) {
                problems.add("the quote from " + evidence.id() + " is too short");
            } else if (!normalize(result.text()).contains(quote)) {
                problems.add("the quote from " + evidence.id() + " does not appear in that result");
            }
        }
        if (diagnosis.status() == Status.DIAGNOSED) {
            if (!system.components().contains(String.valueOf(diagnosis.component()))) {
                problems.add("component must be one of the listed values");
            }
            if (!system.faultNames().contains(String.valueOf(diagnosis.faultType()))) {
                problems.add("faultType must be one of the listed values");
            }
        }
        if (diagnosis.proposedAction() != null) checkAction(diagnosis.proposedAction(), results, system, problems);
        return problems;
    }

    /** The target of an action must have been seen in a result, so the model can't invent an offset. */
    private static void checkAction(Action action, Map<String, Result> results, SystemProfile system,
            List<String> problems) {
        String tool = action.tool() == null ? "" : action.tool();
        switch (tool) {
            case "skip_to_dlq" -> {
                if (action.partition() == null || action.offset() == null) {
                    problems.add("skip_to_dlq needs partition and offset");
                } else if (!seen("partition=" + action.partition() + " offset=" + action.offset() + " ", results)) {
                    problems.add("no result shows partition=%d offset=%d".formatted(action.partition(), action.offset()));
                }
            }
            case "restart_service" -> {
                if (!system.restartable().contains(String.valueOf(action.service()))) {
                    problems.add("restart_service needs one of these services: " + String.join(", ", system.restartable()));
                }
            }
            case "rollback_change" -> {
                if (action.changeId() == null || !seen("id=" + action.changeId() + " ", results)) {
                    problems.add("rollback_change needs a changeId from list_changes");
                }
            }
            default -> problems.add("unknown action " + tool);
        }
    }

    private static boolean seen(String text, Map<String, Result> results) {
        return results.values().stream().anyMatch(result -> normalize(result.text()).contains(text));
    }

    private static String normalize(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }
}
