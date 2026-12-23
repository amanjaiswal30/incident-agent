package dev.incidentagent.agent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What an investigation concludes. The model fills this in by calling the submit_diagnosis tool. */
public record Diagnosis(Status status, String component, String faultType, String summary, List<Evidence> evidence,
        List<String> ruledOut, String confidence, Action proposedAction) {

    public enum Status { DIAGNOSED, NO_FAULT, INSUFFICIENT_EVIDENCE }

    public record Evidence(String id, String quote) {
    }

    /** Which fields are used depends on the tool. */
    public record Action(String tool, Integer partition, Long offset, String service, String changeId) {

        Map<String, Object> arguments() {
            var args = new LinkedHashMap<String, Object>();
            switch (tool) {
                case "skip_to_dlq" -> {
                    args.put("partition", partition);
                    args.put("offset", offset);
                }
                case "restart_service" -> args.put("service", service);
                case "rollback_change" -> args.put("changeId", changeId);
                default -> throw new IllegalArgumentException("Unknown action " + tool);
            }
            return args;
        }
    }

    public Diagnosis {
        evidence = evidence == null ? List.of() : evidence;
        ruledOut = ruledOut == null ? List.of() : ruledOut;
    }

    static Diagnosis inconclusive(String reason) {
        return new Diagnosis(Status.INSUFFICIENT_EVIDENCE, null, null, reason, null, null, "LOW", null);
    }

    static final List<String> COMPONENTS =
            List.of("order-api", "order-worker", "payments", "kafka", "redis", "postgres", "clients");

    static final String SCHEMA = """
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
            """.formatted(quoted(COMPONENTS), quoted(List.of(FaultType.values())));

    private static String quoted(List<?> values) {
        return values.stream().map(value -> "\"" + value + "\"").collect(java.util.stream.Collectors.joining(", "));
    }
}
