package dev.incidentagent.agent;

import dev.incidentagent.agent.Diagnosis.Action;
import java.util.List;
import java.util.stream.Collectors;

/**
 * What an investigation starts with besides the alert. Everything here is advice. None of it can be quoted as evidence.
 *
 * @param runbook  null if this alert has none
 * @param mistakes earlier wrong answers for this alert, as text; empty if there are none
 * @param known    causes that people confirmed for this alert, most frequent first
 * @param rounds   earlier rounds of this same incident, whose fix didn't help
 */
record Briefing(Runbook runbook, String mistakes, List<Known> known, List<Round> rounds) {

    static final Briefing EMPTY = new Briefing(null, "", List.of(), List.of());

    /** @param fixedBy the action after which the alert cleared; null if there was none */
    record Known(String actual, String note, int times, Action fixedBy) {

        String faultType() {
            return actual.split(" ", 2)[0];
        }
    }

    record Round(int number, Diagnosis diagnosis) {
    }

    String describeKnown() {
        return known.stream().map(k -> "- %s%s.%s%s".formatted(k.actual(), k.times() > 1 ? " (" + k.times() + " times)" : "",
                k.fixedBy() == null ? "" : " Fixed by " + k.fixedBy().tool() + ".",
                k.note().isEmpty() ? "" : " How to tell: " + k.note())).collect(Collectors.joining("\n"));
    }

    String describeRounds() {
        return rounds.stream().map(r -> "- Round %d concluded %s in %s. A person approved %s %s and it ran, but the alert kept firing."
                .formatted(r.number(), r.diagnosis().faultType(), r.diagnosis().component(),
                        r.diagnosis().proposedAction().tool(), r.diagnosis().proposedAction().arguments()))
                .collect(Collectors.joining("\n"));
    }

    boolean alreadyTried(Action action) {
        return action != null && rounds.stream().anyMatch(round -> action.equals(round.diagnosis().proposedAction()));
    }
}
