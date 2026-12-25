package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.SystemProfile;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The form the model fills in to finish, as a JSON schema. {@link Diagnosis} is the same form as a Java object.
 * Components and fault types are closed lists, so the model can't invent one.
 */
final class DiagnosisForm {

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "status": {"type": "string", "enum": ["DIAGNOSED", "NO_FAULT", "INSUFFICIENT_EVIDENCE"]},
                "component": {"type": "string",
                  "enum": [%s],
                  "description": "Where the cause is, not where the symptom shows"},
                "faultType": {"type": "string", "enum": [%s]},
                "summary": {"type": "string", "description": "The cause in one or two sentences"},
                "evidence": {"type": "array", "items": {"type": "object", "properties": {
                    "id": {"type": "string", "description": "Evidence ID such as E3"},
                    "quote": {"type": "string", "description": "Text copied exactly from that result"}},
                  "required": ["id", "quote"]}},
                "ruledOut": {"type": "array", "items": {"type": "string"},
                  "description": "Fault types you considered and rejected"},
                "confidence": {"type": "string", "enum": ["HIGH", "MEDIUM", "LOW"]},
                "proposedAction": {"type": "object",
                  "description": "Optional. Leave out if no listed action would fix the cause",
                  "properties": {
                    "tool": {"type": "string", "enum": ["skip_to_dlq", "restart_service", "rollback_change"]},
                    "partition": {"type": "integer"}, "offset": {"type": "integer"},
                    "service": {"type": "string"}, "changeId": {"type": "string"}},
                  "required": ["tool"]}
              },
              "required": ["status", "summary", "evidence", "confidence"]
            }
            """;

    private DiagnosisForm() {
    }

    static String schemaFor(SystemProfile system) {
        return SCHEMA.formatted(quoted(system.components()), quoted(system.faultNames()));
    }

    private static String quoted(List<String> values) {
        return values.stream().map(value -> "\"" + value + "\"").collect(Collectors.joining(", "));
    }
}
