package dev.incidentagent.agent.store;

/**
 * @param proposeActions false for evaluations
 * @param useRunbook     missing in rows of older versions, which means yes
 * @param hiddenCause    a fault type whose runbook steps are left out, to test the agent on a cause that its runbook doesn't cover;
 *                       null hides nothing
 * @param unlisted       also leave it out of the list of fault types, so the right answer becomes OTHER
 */
public record InvestigationOptions(boolean useKnowledge, boolean useLessons, boolean proposeActions, Boolean useRunbook,
        String hiddenCause, Boolean unlisted) {

    /** For a real alert: everything the agent has. */
    public static final InvestigationOptions LIVE = new InvestigationOptions(true, true, true, true, null, false);

    public InvestigationOptions {
        useRunbook = useRunbook == null || useRunbook;
        unlisted = Boolean.TRUE.equals(unlisted);
    }

    /** Added to the stored version, because a run with less help must not be averaged with the others. */
    public String versionSuffix() {
        return hiddenCause == null ? "" : unlisted ? "+unlisted" : "+runbook-gap";
    }
}
