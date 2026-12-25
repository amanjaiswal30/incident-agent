package dev.incidentagent.tools.knowledge;

/** One section of a runbook article. */
public record KnowledgeChunk(String id, String source, String title, String content) {
}
