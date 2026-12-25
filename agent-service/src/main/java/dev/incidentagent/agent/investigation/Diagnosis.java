package dev.incidentagent.agent.investigation;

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
}
