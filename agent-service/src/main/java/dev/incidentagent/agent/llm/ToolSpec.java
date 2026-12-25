package dev.incidentagent.agent.llm;

/**
 * A tool as the model sees it.
 *
 * @param inputSchema the form it has to fill in, as a JSON schema
 */
public record ToolSpec(String name, String description, String inputSchema) {
}
