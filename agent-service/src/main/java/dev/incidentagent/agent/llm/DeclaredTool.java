package dev.incidentagent.agent.llm;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/** Tells Spring AI that a tool exists, without letting it run the tool. */
record DeclaredTool(ToolSpec spec) implements ToolCallback {

    @Override
    public ToolDefinition getToolDefinition() {
        return ToolDefinition.builder().name(spec.name()).description(spec.description())
                .inputSchema(spec.inputSchema()).build();
    }

    @Override
    public String call(String input) {
        throw new UnsupportedOperationException("Tools are run by the investigation loop");
    }
}
