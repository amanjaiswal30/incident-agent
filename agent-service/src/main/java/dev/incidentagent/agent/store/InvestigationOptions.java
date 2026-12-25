package dev.incidentagent.agent.store;

/**
 * @param proposeActions false for evaluations
 * @param useRunbook     missing in rows of older versions, which means yes
 */
public record InvestigationOptions(boolean useKnowledge, boolean useLessons, boolean proposeActions, Boolean useRunbook) {
    public InvestigationOptions {
        useRunbook = useRunbook == null || useRunbook;
    }
}
