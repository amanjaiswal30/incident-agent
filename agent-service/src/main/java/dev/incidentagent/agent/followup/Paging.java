package dev.incidentagent.agent.followup;

import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Diagnosis;
import dev.incidentagent.agent.investigation.DiagnosisStatus;
import dev.incidentagent.agent.investigation.Recorder;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.team.Teams;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decides which team should hear about an incident and asks the gateway to page it. The team comes from
 * config/teams.yml and never from the model, so text in a log can't redirect a page.
 */
@Component
public class Paging {

    private final Teams teams;
    private final ToolBox gateway;
    private final JsonMapper json;

    public Paging(Teams teams, ToolBox gateway, JsonMapper json) {
        this.teams = teams;
        this.gateway = gateway;
        this.json = json;
    }

    public TeamPage decide(Diagnosis diagnosis) {
        if (!teams.enabled() || diagnosis.status() == DiagnosisStatus.NO_FAULT) return TeamPage.NOBODY;
        if (diagnosis.status() == DiagnosisStatus.INSUFFICIENT_EVIDENCE) return onCall("The agent could not find the cause.");
        var owner = teams.ownerOf(diagnosis.component());
        // The alert has reached the on-call team already.
        if (owner.isEmpty() || owner.get().name().equals(teams.onCall())) return TeamPage.NOBODY;
        if (!teams.confidence().contains(String.valueOf(diagnosis.confidence()))) {
            return onCall("The cause may be in %s, but the agent is not sure enough to page %s."
                    .formatted(diagnosis.component(), owner.get().name()));
        }
        return new TeamPage(owner.get().name(), "Your team owns " + diagnosis.component() + ".");
    }

    public TeamPage onCall(String reason) {
        return teams.enabled() ? new TeamPage(teams.onCall(), reason) : TeamPage.NOBODY;
    }

    /** @param incident the first round, so that every round together pages a team only once */
    public void send(UUID incident, Alert alert, Diagnosis diagnosis, TeamPage page, Recorder recorder) {
        var args = message(incident, alert, diagnosis, page);
        long start = System.nanoTime();
        String answer;
        try {
            answer = gateway.call(Teams.TOOL, args, Map.of("investigationId", incident.toString())).text();
        } catch (ToolCallException e) {
            answer = "ERROR: " + e.getMessage();
        }
        recorder.step("PAGE", page.team(), null, json.writeValueAsString(args), answer, (System.nanoTime() - start) / 1_000_000);
    }

    /** Written by code from the checked diagnosis. The quotes went through the gateway's redaction. */
    static Map<String, Object> message(UUID incident, Alert alert, Diagnosis diagnosis, TeamPage page) {
        boolean found = diagnosis != null && diagnosis.status() == DiagnosisStatus.DIAGNOSED;
        var text = new StringBuilder(page.reason());
        if (alert.annotations().containsKey("summary")) text.append("\nAlert: ").append(alert.annotations().get("summary"));
        if (diagnosis != null && diagnosis.summary() != null) text.append(found ? "\nCause: " : "\nResult: ").append(diagnosis.summary());
        if (found && !diagnosis.evidence().isEmpty()) {
            text.append("\nEvidence:\n").append(diagnosis.evidence().stream().limit(3)
                    .map(evidence -> "- " + evidence.quote()).collect(Collectors.joining("\n")));
        }
        if (diagnosis != null && !diagnosis.notChecked().isEmpty()) {
            text.append("\nDEGRADED investigation. Could not check, no answer: ").append(String.join(", ", diagnosis.notChecked()));
        }
        text.append("\nConfidence: ").append(found ? diagnosis.confidence() : "none").append("\nIncident: ").append(incident);
        String title = alert.labels().getOrDefault("alertname", "Alert") + ": "
                + (found ? diagnosis.faultType() + " in " + diagnosis.component() : "needs a person");
        return new TreeMap<>(Map.of("team", page.team(), "title", title, "message", text.toString()));
    }
}
