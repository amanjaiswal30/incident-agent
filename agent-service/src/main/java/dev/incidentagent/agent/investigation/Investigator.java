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
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public Investigator(ModelClient model, ToolBox gateway, JsonMapper json) {
        this(model, gateway, json, Clock.systemUTC());
    }

    Investigator(ModelClient model, ToolBox gateway, JsonMapper json, Clock clock) {
        this.model = model;
        this.gateway = gateway;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Runs one investigation to its end. Takes minutes, so call it from a worker thread.
     *
     * @param briefing what is known from earlier incidents
     * @param recorder is told about every step as it happens
     * @param settings what this investigation may know; an evaluation can hide a part of it
     */
    public InvestigationResult investigate(String id, Alert alert, Strategy strategy, boolean useKnowledge, Briefing briefing,
            Recorder recorder, AgentProperties settings) {
        return new InvestigationRun(id, alert, strategy, useKnowledge, briefing, recorder, model, gateway,
                new InvestigationTools(gateway, settings.system(), json), settings, json, clock).run();
    }
}
