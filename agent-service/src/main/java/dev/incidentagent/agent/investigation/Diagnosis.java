package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.SystemProfile;
import java.util.List;

/**
 * What an investigation concludes. The model fills this in by calling the submit_diagnosis tool.
 *
 * @param notChecked sources that didn't answer. Set by code; anything the model writes here is replaced
 */
public record Diagnosis(DiagnosisStatus status, String component, String faultType, String summary, List<Evidence> evidence,
        List<String> ruledOut, String confidence, ProposedAction proposedAction, List<String> notChecked) {

    public Diagnosis {
        evidence = evidence == null ? List.of() : evidence;
        ruledOut = ruledOut == null ? List.of() : ruledOut;
        notChecked = notChecked == null ? List.of() : notChecked;
    }

    public Diagnosis withNotChecked(List<String> sources) {
        return new Diagnosis(status, component, faultType, summary, evidence, ruledOut, confidence, proposedAction, sources);
    }

    public static Diagnosis inconclusive(String reason) {
        return new Diagnosis(DiagnosisStatus.INSUFFICIENT_EVIDENCE, null, null, reason, null, null, "LOW", null, null);
    }

    /** Filled in by {@link SystemProfile#diagnosisSchema()}. */
    public static final String SCHEMA = """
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
}
