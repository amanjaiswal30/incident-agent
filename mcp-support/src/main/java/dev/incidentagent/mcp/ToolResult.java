package dev.incidentagent.mcp;

/**
 * What a tool answered.
 *
 * @param isError true if the call was refused or failed
 */
public record ToolResult(String text, boolean isError) {
}
