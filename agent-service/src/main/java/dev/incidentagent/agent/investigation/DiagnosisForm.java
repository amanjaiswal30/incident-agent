package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.SystemProfile;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The form the model fills in to finish, as a JSON schema. {@link Diagnosis} is the same form as a Java object.
 * Components and fault types are closed lists, so the model can't invent one.
 */
final class DiagnosisForm {

    private static final String SCHEMA = PromptFile.read("diagnosis-form.json");

    private DiagnosisForm() {
    }

    static String schemaFor(SystemProfile system) {
        return SCHEMA.formatted(quoted(system.components()), quoted(system.faultNames()));
    }

    private static String quoted(List<String> values) {
        return values.stream().map(value -> "\"" + value + "\"").collect(Collectors.joining(", "));
    }
}
