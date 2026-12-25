package dev.incidentagent.agent.followup;

/** @param team null if nobody needs a page */
public record TeamPage(String team, String reason) {
    static final TeamPage NOBODY = new TeamPage(null, "");
}
