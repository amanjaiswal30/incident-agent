package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.AgentProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Puts the instructions for the model together. The texts are in src/main/resources/prompts and not in the config
 * folder, because the rules in them protect against bad input and bad guesses, so a change needs a code review. The
 * system itself is described in the config file. langgraph-agent reads the same texts.
 */
public final class Prompts {

    /** Change it when a prompt changes for a reason worth naming. */
    private static final String NAME = "2026-12-v8";

    private static final String SYSTEM = PromptFile.read("system.txt");
    private static final String INVESTIGATE = PromptFile.read("investigate.txt");
    private static final String FOLLOW_RUNBOOK = PromptFile.read("follow-runbook.txt");
    private static final String CONCLUDE = PromptFile.read("conclude.txt");

    private Prompts() {
    }

    static String system(Strategy strategy, boolean runbook, AgentProperties properties) {
        return SYSTEM.formatted(properties.system().description().strip(),
                strategy != Strategy.AGENT ? CONCLUDE
                        : runbook ? FOLLOW_RUNBOOK.formatted(properties.limits().maxToolCalls()) : INVESTIGATE.formatted(properties.checks().agent().size(),
                        properties.limits().maxToolCalls()),
                properties.system().describeFaultTypes());
    }

    /**
     * Stored with every run. The last part is computed from everything in the config file that the model sees or that
     * limits it, so results from different settings can't be mixed up by accident.
     */
    public static String version(AgentProperties properties) {
        var text = new StringBuilder(DiagnosisForm.schemaFor(properties.system())).append(properties.checks()).append(properties.limits())
                .append(properties.runbooks()).append(system(Strategy.AGENT, true, properties));
        for (Strategy strategy : Strategy.values()) text.append(system(strategy, false, properties));
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return NAME + "-" + HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
