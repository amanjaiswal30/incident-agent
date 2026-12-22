package dev.incidentagent.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** An MCP client that connects on first use and reconnects after the server restarts. */
public class RemoteTools implements ToolBox, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RemoteTools.class);

    private final String baseUrl;
    private final Duration timeout;
    private McpSyncClient client;

    public RemoteTools(String baseUrl, Duration timeout) {
        this.baseUrl = baseUrl;
        this.timeout = timeout;
    }

    @Override
    public List<Tool> list() {
        try {
            return client().listTools().tools();
        } catch (RuntimeException e) {
            log.info("Listing tools at {} failed, reconnecting: {}", baseUrl, e.getMessage());
            close();
            return client().listTools().tools();
        }
    }

    /** Never retries by itself: the caller knows whether repeating the call is safe. */
    @Override
    public ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta) {
        try {
            var request = CallToolRequest.builder(tool).arguments(args).meta(meta).build();
            return toResult(client().callTool(request));
        } catch (RuntimeException e) {
            close();
            throw new ToolCallException("Call to " + tool + " failed: " + e.getMessage(), e);
        }
    }

    private static ToolResult toResult(CallToolResult result) {
        String text = result.content().stream()
                .filter(TextContent.class::isInstance)
                .map(content -> ((TextContent) content).text())
                .collect(Collectors.joining("\n"));
        return new ToolResult(text, Boolean.TRUE.equals(result.isError()));
    }

    private synchronized McpSyncClient client() {
        if (client == null) {
            var created = McpClient.sync(HttpClientStreamableHttpTransport.builder(baseUrl).build())
                    .requestTimeout(timeout)
                    .build();
            created.initialize();
            client = created;
        }
        return client;
    }

    @Override
    public synchronized void close() {
        if (client != null) {
            try {
                client.close();
            } catch (RuntimeException e) {
                log.debug("Closing the MCP client failed", e);
            }
            client = null;
        }
    }
}
