package dev.incidentagent.tools.read;

import static dev.incidentagent.tools.read.ToolText.isSet;
import static dev.incidentagent.tools.read.ToolText.unavailable;

import dev.incidentagent.tools.config.ToolsProperties;
import dev.incidentagent.tools.knowledge.KnowledgeBase;
import dev.incidentagent.tools.knowledge.KnowledgeChunk;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Searches the written runbook articles. */
@Component
class KnowledgeTools {

    private final KnowledgeBase knowledge;
    private final ToolsProperties limits;

    KnowledgeTools(KnowledgeBase knowledge, ToolsProperties limits) {
        this.knowledge = knowledge;
        this.limits = limits;
    }

    @McpTool(name = "search_knowledge", annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false,
            openWorldHint = false),
            description = "Search the runbooks for how to tell similar problems apart. General advice, not evidence.")
    String searchKnowledge(@McpToolParam(description = "Symptoms or question, in a few words") String query) {
        if (!isSet(query)) return "Give a few words to search for.";
        List<KnowledgeChunk> found;
        try {
            found = knowledge.search(query, limits.knowledgeResults());
        } catch (RuntimeException e) {
            return unavailable("The runbook search", e);
        }
        if (found.isEmpty()) return "No runbook section matches.";
        return found.stream().map(c -> "[%s] %s\n%s".formatted(c.source(), c.title(), c.content()))
                .collect(Collectors.joining("\n\n"));
    }
}
