package dev.incidentagent.agent;

import dev.incidentagent.agent.AgentProperties.Call;
import dev.incidentagent.agent.AgentProperties.Checks;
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

    List<Call> fixedCalls(Checks checks, Alert alert, boolean useKnowledge) {
        var calls = new ArrayList<>(switch (this) {
            case AGENT -> checks.agent();
            case SCRIPT -> checks.script();
            case SINGLE_PROMPT -> checks.singlePrompt();
        });
        if (this == SCRIPT && useKnowledge) {
            String summary = alert.annotations().getOrDefault("summary", alert.labels().toString());
            calls.add(new Call("search_knowledge", Map.of("query", summary)));
        }
        return calls;
    }
}
