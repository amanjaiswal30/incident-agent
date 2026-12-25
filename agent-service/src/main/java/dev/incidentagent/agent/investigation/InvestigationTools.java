package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.SystemProfile;
import dev.incidentagent.agent.llm.ToolSpec;
import dev.incidentagent.agent.source.Source;
import dev.incidentagent.agent.source.SourceReport;
import dev.incidentagent.mcp.ToolBox;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tools a model is offered: every read tool of the gateway, plus two that exist only inside the loop. One runs
 * the next runbook step, the other submits the diagnosis.
 */
final class InvestigationTools {

    static final String SUBMIT = "submit_diagnosis";
    static final String RUN_STEP = "run_step";
    /** An extra field in the form of every tool, for the person who watches. It is removed before the tool is called. */
    static final String WHY = "why";

    private static final ToolSpec RUN_STEP_TOOL = new ToolSpec(RUN_STEP, "Run the checks of one runbook step.", """
            {"type": "object", "properties": {"step": {"type": "integer",
              "description": "Step number. Leave it out for the next step that hasn't been run"}}}""");

    private final ToolBox gateway;
    private final JsonMapper json;
    private final ToolSpec submit;

    InvestigationTools(ToolBox gateway, SystemProfile system, JsonMapper json) {
        this.gateway = gateway;
        this.json = json;
        this.submit = new ToolSpec(SUBMIT, "Finish the investigation with a conclusion.", DiagnosisForm.schemaFor(system));
    }

    /** The only tool left when a limit is reached. */
    ToolSpec submit() {
        return submit;
    }

    /**
     * Tools that change something are never offered. The model can only propose an action in its diagnosis.
     *
     * @param down sources that don't answer, whose tools are left out
     */
    List<ToolSpec> readTools(boolean useKnowledge, Collection<String> down) {
        return gateway.list().stream()
                .filter(tool -> tool.annotations() != null && Boolean.TRUE.equals(tool.annotations().readOnlyHint()))
                .filter(tool -> !tool.name().equals(Alert.CHECK_TOOL) && !tool.name().equals(SourceReport.TOOL))
                .filter(tool -> !down.contains(Source.of(tool.name())))
                .filter(tool -> useKnowledge || !tool.name().equals("search_knowledge"))
                // A fixed order, because the provider can only reuse a start that is identical.
                .sorted(Comparator.comparing(Tool::name))
                .map(tool -> new ToolSpec(tool.name(), tool.description(), json.writeValueAsString(tool.inputSchema())))
                .toList();
    }

    /** The complete list for the model. It stays the same for the whole investigation, which keeps the cache useful. */
    List<ToolSpec> offer(List<ToolSpec> readTools, boolean hasRunbook) {
        var offered = new ArrayList<ToolSpec>();
        readTools.forEach(tool -> offered.add(withReason(tool)));
        if (hasRunbook) offered.add(withReason(RUN_STEP_TOOL));
        offered.add(submit);
        return offered;
    }

    /**
     * Adds a field for the reason to a tool's form. A model that has to fill it in says why far more reliably than one
     * that is asked to.
     */
    private ToolSpec withReason(ToolSpec tool) {
        var schema = json.readValue(tool.inputSchema(), new TypeReference<LinkedHashMap<String, Object>>() { });
        var fields = new LinkedHashMap<String, Object>();
        fields.put(WHY, Map.of("type", "string", "description",
                "One or two short sentences for the person who watches: what the results so far show, and what this call should settle"));
        if (schema.get("properties") instanceof Map<?, ?> own) own.forEach((name, field) -> fields.put(String.valueOf(name), field));
        var required = new ArrayList<Object>(List.of(WHY));
        if (schema.get("required") instanceof List<?> own) required.addAll(own);
        schema.put("properties", fields);
        schema.put("required", required);
        return new ToolSpec(tool.name(), tool.description(), json.writeValueAsString(schema));
    }
}
