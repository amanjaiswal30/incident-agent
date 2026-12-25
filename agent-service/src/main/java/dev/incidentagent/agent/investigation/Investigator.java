package dev.incidentagent.agent.investigation;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.llm.ModelClient;
import dev.incidentagent.mcp.ToolBox;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Finds the cause of an alert. Each investigation gets its own {@link InvestigationRun}, where the loop is. */
@Component
public class Investigator {

    private final ModelClient model;
    private final ToolBox gateway;
    private final AgentProperties properties;
    private final InvestigationTools tools;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public Investigator(ModelClient model, ToolBox gateway, AgentProperties properties, JsonMapper json) {
        this(model, gateway, properties, json, Clock.systemUTC());
    }

    Investigator(ModelClient model, ToolBox gateway, AgentProperties properties, JsonMapper json, Clock clock) {
        this.model = model;
        this.gateway = gateway;
        this.properties = properties;
        this.tools = new InvestigationTools(gateway, properties.system(), json);
        this.json = json;
        this.clock = clock;
    }

    /**
     * Runs one investigation to its end. Takes minutes, so call it from a worker thread.
     *
     * @param briefing what is known from earlier incidents
     * @param recorder is told about every step as it happens
     */
    public InvestigationResult investigate(String id, Alert alert, Strategy strategy, boolean useKnowledge, Briefing briefing,
            Recorder recorder) {
        return new InvestigationRun(id, alert, strategy, useKnowledge, briefing, recorder, model, gateway, tools, properties,
                json, clock).run();
    }
}
