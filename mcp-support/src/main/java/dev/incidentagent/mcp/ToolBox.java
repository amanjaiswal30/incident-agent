package dev.incidentagent.mcp;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;

public interface ToolBox {

    List<Tool> list();

    ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta);
}
