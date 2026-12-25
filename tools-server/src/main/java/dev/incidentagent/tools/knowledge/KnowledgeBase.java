package dev.incidentagent.tools.knowledge;

import dev.incidentagent.security.Destination;
import dev.incidentagent.tools.config.ToolsProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runbook search. Keyword search always works. With an embedding model configured, results are combined
 * with vector search, because error codes match well on words and descriptions match well on meaning.
 */
@Component
public class KnowledgeBase {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBase.class);
    private static final int CANDIDATES = 10;

    private final JdbcClient jdbc;
    private final Path dir;
    private final EmbeddingModel embeddings;
    private final TransactionTemplate transaction;

    public KnowledgeBase(JdbcClient jdbc, PlatformTransactionManager transactions, ToolsProperties properties, ObjectProvider<EmbeddingModel> embeddings,
            @Value("${spring.ai.openai.base-url}") String embeddingUrl) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.dir = properties.knowledgeDir();
        var model = embeddings.getIfAvailable();
        if (model != null && Destination.isOutside(embeddingUrl)) {
            // Every search would send text there without a person being asked.
            log.warn("Vector search is off: {} is outside this machine. Use a local embedding model.", Destination.host(embeddingUrl));
            model = null;
        }
        this.embeddings = model;
    }

    @EventListener(ApplicationReadyEvent.class)
    void load() {
        var chunks = readAll(dir);
        // Two copies can start together. The lock makes one wait, and searches see either the old set or the new one.
        transaction.executeWithoutResult(status -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(74001)").query((row, n) -> 0).list();
            jdbc.sql("DELETE FROM knowledge_chunk").update();
            for (KnowledgeChunk chunk : chunks) {
                jdbc.sql("""
                        INSERT INTO knowledge_chunk (id, source, title, content, embedding)
                        VALUES (:id, :source, :title, :content, CAST(:embedding AS vector))
                        """)
                        .param("id", chunk.id()).param("source", chunk.source())
                        .param("title", chunk.title()).param("content", chunk.content())
                        .param("embedding", embeddings == null ? null : embed(chunk.title() + "\n" + chunk.content()),
                                java.sql.Types.VARCHAR)
                        .update();
            }
        });
        log.info("Loaded {} runbook sections; vector search is {}", chunks.size(), embeddings == null ? "off" : "on");
    }

    public void check() {
        jdbc.sql("SELECT EXISTS (SELECT FROM knowledge_chunk)").query(Boolean.class).single();
    }

    public List<KnowledgeChunk> search(String query, int limit) {
        var rankings = new ArrayList<List<KnowledgeChunk>>();
        rankings.add(jdbc.sql("""
                SELECT id, source, title, content
                FROM knowledge_chunk, CAST(replace(CAST(plainto_tsquery('english', :query) AS text), '&', '|') AS tsquery) AS q
                WHERE words @@ q ORDER BY ts_rank(words, q) DESC, id LIMIT :limit
                """).param("query", query).param("limit", CANDIDATES).query(KnowledgeChunk.class).list());
        if (embeddings != null) {
            rankings.add(jdbc.sql("""
                    SELECT id, source, title, content FROM knowledge_chunk
                    ORDER BY embedding <=> CAST(:query AS vector), id LIMIT :limit
                    """).param("query", embed(query)).param("limit", CANDIDATES).query(KnowledgeChunk.class).list());
        }
        return merge(rankings, limit);
    }

    /** Reciprocal rank fusion: rewards results near the top of either list without comparing their scores. */
    public static List<KnowledgeChunk> merge(List<List<KnowledgeChunk>> rankings, int limit) {
        var scores = new HashMap<String, Double>();
        var chunks = new LinkedHashMap<String, KnowledgeChunk>();
        for (var ranking : rankings) {
            for (int rank = 0; rank < ranking.size(); rank++) {
                var chunk = ranking.get(rank);
                chunks.putIfAbsent(chunk.id(), chunk);
                scores.merge(chunk.id(), 1.0 / (60 + rank + 1), Double::sum);
            }
        }
        return chunks.values().stream()
                .sorted((a, b) -> Double.compare(scores.get(b.id()), scores.get(a.id())))
                .limit(limit).toList();
    }

    static List<KnowledgeChunk> readAll(Path dir) {
        if (!Files.isDirectory(dir)) return List.of();
        var chunks = new ArrayList<KnowledgeChunk>();
        try (var files = Files.newDirectoryStream(dir, "*.md")) {
            for (Path file : files) chunks.addAll(split(file.getFileName().toString(), Files.readString(file)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return chunks;
    }

    /** One chunk per "## " section. */
    public static List<KnowledgeChunk> split(String source, String markdown) {
        var chunks = new ArrayList<KnowledgeChunk>();
        for (String section : markdown.split("(?m)^## ")) {
            int newline = section.indexOf('\n');
            if (newline < 0 || section.startsWith("# ")) continue;
            chunks.add(new KnowledgeChunk(source + "#" + chunks.size(), source, section.substring(0, newline).trim(),
                    section.substring(newline).trim()));
        }
        return chunks;
    }

    private String embed(String text) {
        return Arrays.toString(embeddings.embed(text));
    }
}
