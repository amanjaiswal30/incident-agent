package dev.incidentagent.agent.followup;

import static org.assertj.core.api.Assertions.assertThat;

import dev.incidentagent.agent.config.TestConfig;
import dev.incidentagent.agent.investigation.Alert;
import dev.incidentagent.agent.investigation.Diagnosis;
import dev.incidentagent.agent.investigation.DiagnosisStatus;
import dev.incidentagent.agent.investigation.Evidence;
import dev.incidentagent.agent.report.Coverage;
import dev.incidentagent.agent.report.CoverageCheck;
import dev.incidentagent.agent.store.FollowUpState;
import dev.incidentagent.agent.store.InvestigationStep;
import dev.incidentagent.team.Teams;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

class PagingTest {

    private final Teams teams = teams();
    private final Paging paging = new Paging(teams, null, null);

    @Test
    void theOwnerOfTheCauseIsPagedAndNotTheTeamThatHasTheAlertAlready() {
        assertThat(paging.decide(diagnosis("payments", "HIGH")).team()).isEqualTo("payments-team");
        assertThat(paging.decide(diagnosis("redis", "HIGH")).team()).isEqualTo("platform-team");
        assertThat(paging.decide(diagnosis("order-worker", "HIGH")).team()).isNull();
    }

    @Test
    void withoutStrongEvidenceNobodyElseIsWoken() {
        assertThat(paging.decide(diagnosis("payments", "MEDIUM")).team()).isEqualTo("orders-team");
        assertThat(paging.decide(Diagnosis.inconclusive("nothing fits")).team()).isEqualTo("orders-team");
        assertThat(paging.decide(new Diagnosis(DiagnosisStatus.NO_FAULT, null, null, "busy", null, null, "HIGH", null, null)).team()).isNull();
    }

    @Test
    void everyComponentHasAnOwner() {
        assertThat(TestConfig.with(Map.of()).system().components())
                .allSatisfy(component -> assertThat(teams.ownerOf(component)).as(component).isPresent());
    }

    @Test
    void theMessageHoldsTheCauseAndItsEvidence() {
        var alert = new Alert("firing", Map.of("alertname", "OrderErrorsHigh"), Map.of("summary", "Customers get errors"), null, null);
        var diagnosis = diagnosis("payments", "HIGH");

        var message = Paging.message(UUID.randomUUID(), alert, diagnosis, paging.decide(diagnosis));

        assertThat(message).containsEntry("team", "payments-team").containsEntry("title", "OrderErrorsHigh: DEPENDENCY_TIMEOUT in payments");
        assertThat(message.get("message").toString()).contains("Your team owns payments", "Customers get errors", "- did not answer within 2000 ms");
    }

    @Test
    void theMessageSaysWhatCouldNotBeChecked() {
        var diagnosis = Diagnosis.inconclusive("nothing fits").withNotChecked(List.of("Prometheus"));

        assertThat(Paging.message(UUID.randomUUID(), new Alert("firing", null, null, null, null), diagnosis, paging.decide(diagnosis)))
                .hasEntrySatisfying("message", text -> assertThat(text.toString()).contains("Could not check, no answer: Prometheus"));
    }

    @Test
    void theListOfChecksShowsReasonsAndOutages() {
        var coverage = Coverage.of(List.of(step("RUNBOOK", "step 1", "Is it slow?", "look"),
                step("TOOL_CALL", "query_metric", "{}", "UNAVAILABLE: Prometheus did not answer. refused"),
                step("MODEL_CALL", "m", "", ""), step("TOOL_CALL", "search_logs", "{}", "2 kinds of line")));

        assertThat(coverage.checks()).extracting(CoverageCheck::source).containsExactly("Prometheus", "Logs");
        assertThat(coverage.checks()).extracting(CoverageCheck::answered).containsExactly(false, true);
        assertThat(coverage.checks()).extracting(CoverageCheck::reason).containsExactly("Is it slow?", "");
        assertThat(coverage.notAsked()).containsExactly("Kafka", "Change history", "Postgres", "Runbook articles");
    }

    private static InvestigationStep step(String kind, String name, String request, String response) {
        return new InvestigationStep(1, kind, name, "E1", request, response, 1, null);
    }

    @Test
    void onlyAClearAnswerEndsTheWaiting() {
        assertThat(FollowUps.state("PENDING_APPROVAL approvalId=x")).isNull();
        assertThat(FollowUps.state("ALREADY_APPROVED approvalId=x")).isNull();
        assertThat(FollowUps.state("ALREADY_EXECUTED approvalId=x")).isEqualTo(FollowUpState.VERIFYING);
        assertThat(FollowUps.state("ALREADY_REJECTED approvalId=x")).isEqualTo(FollowUpState.REJECTED);
    }

    private static Diagnosis diagnosis(String component, String confidence) {
        return new Diagnosis(DiagnosisStatus.DIAGNOSED, component, "DEPENDENCY_TIMEOUT", "It is slow.",
                List.of(new Evidence("E1", "did not answer within 2000 ms")), null, confidence, null, null);
    }

    static Teams teams() {
        try {
            var file = new YamlPropertySourceLoader().load("teams", new ClassPathResource("defaults/teams.yml"));
            return new Binder(ConfigurationPropertySources.from(file)).bind("paging", Teams.class).get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
