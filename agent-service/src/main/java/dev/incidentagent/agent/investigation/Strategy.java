package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.OpeningChecks;
import dev.incidentagent.agent.config.ToolCheck;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The three systems the evaluation compares. They differ only in how evidence is gathered. */
public enum Strategy {

    /** A few checks that nearly every incident needs, then the model chooses every tool call. */
    AGENT,
    /** Always the same thorough set of tool calls, then one conclusion. */
    SCRIPT,
    /** A small fixed bundle that a person might paste into a chat, then one conclusion. */
    SINGLE_PROMPT;

    List<ToolCheck> fixedCalls(OpeningChecks checks, Alert alert, boolean useKnowledge) {
        var calls = new ArrayList<>(switch (this) {
            case AGENT -> checks.agent();
            case SCRIPT -> checks.script();
            case SINGLE_PROMPT -> checks.singlePrompt();
        });
        if (this == SCRIPT && useKnowledge) {
            String summary = alert.annotations().getOrDefault("summary", alert.labels().toString());
            calls.add(new ToolCheck("search_knowledge", Map.of("query", summary)));
        }
        return calls;
    }
}
