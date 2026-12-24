package dev.incidentagent.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** An MCP client that connects on first use and reconnects after the server restarts. */
public class RemoteTools implements ToolBox, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RemoteTools.class);

    private final String baseUrl;
    private final Duration timeout;
    private final String token;
    private McpSyncClient client;

    /** @param token sent as "Authorization: Bearer" with every request; empty for none */
    public RemoteTools(String baseUrl, Duration timeout, String token) {
        this.token = token == null ? "" : token.trim();
        this.baseUrl = baseUrl;
        this.timeout = timeout;
    }

    @Override
    public List<Tool> list() {
        var used = client();
        try {
            return used.listTools().tools();
        } catch (RuntimeException e) {
            log.info("Listing tools at {} failed, reconnecting: {}", baseUrl, e.getMessage());
            discard(used);
            return client().listTools().tools();
        }
    }

    /** Never retries by itself: the caller knows whether repeating the call is safe. */
    @Override
    public ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta) {
        McpSyncClient used = null;
        try {
            var request = CallToolRequest.builder(tool).arguments(args).meta(meta).build();
            used = client();
            return toResult(used.callTool(request));
        } catch (RuntimeException e) {
            if (used != null) discard(used);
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
            var created = McpClient.sync(transport())
                    .requestTimeout(timeout)
                    .build();
            created.initialize();
            client = created;
        }
        return client;
    }

    private HttpClientStreamableHttpTransport transport() {
        var builder = HttpClientStreamableHttpTransport.builder(baseUrl);
        if (!token.isEmpty()) builder.requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + token));
        return builder.build();
    }

    /**
     * The next call gets a new connection. Other investigations may still be waiting for an answer on this one, so
     * it is closed only after their calls must have ended.
     */
    private synchronized void discard(McpSyncClient failed) {
        if (client != failed) return;
        client = null;
        CompletableFuture.delayedExecutor(timeout.toMillis(), TimeUnit.MILLISECONDS).execute(() -> close(failed));
    }

    @Override
    public synchronized void close() {
        if (client != null) close(client);
        client = null;
    }

    private static void close(McpSyncClient client) {
        try {
            client.close();
        } catch (RuntimeException e) {
            log.debug("Closing the MCP client failed", e);
        }
    }
}
