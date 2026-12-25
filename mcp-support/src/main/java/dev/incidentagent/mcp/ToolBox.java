package dev.incidentagent.mcp;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;

/** A set of tools somewhere else. The agent uses it for the gateway, and the gateway for the tools server. */
public interface ToolBox {

    List<Tool> list();

    ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta);
}
