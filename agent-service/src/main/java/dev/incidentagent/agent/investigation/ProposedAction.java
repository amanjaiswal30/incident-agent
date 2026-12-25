package dev.incidentagent.agent.investigation;

import java.util.LinkedHashMap;
import java.util.Map;

/** Which fields are used depends on the tool. */
public record ProposedAction(String tool, Integer partition, Long offset, String service, String changeId) {

    public Map<String, Object> arguments() {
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
