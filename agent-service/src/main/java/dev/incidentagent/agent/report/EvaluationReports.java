package dev.incidentagent.agent.report;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** One report for each time evals/run.py ran. It is made from the stored investigations, so it fills in while they run. */
@Repository
public class EvaluationReports {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public EvaluationReports(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The newest first. */
    public List<Map<String, Object>> latest() {
        return jdbc.sql("""
                SELECT score -> 'report' ->> 'id' AS id, max(model) AS model, max(prompt_version) AS version, min(created_at) AS at,
                       count(*) AS finished, count(*) FILTER (WHERE CAST(score ->> 'correct' AS boolean)) AS correct,
                       CAST(max(score ->> 'report') AS text) AS settings
                FROM investigation WHERE score -> 'report' ->> 'id' IS NOT NULL
                GROUP BY 1 ORDER BY min(created_at) DESC LIMIT 50
                """).query((row, n) -> {
                    Map<String, Object> report = new LinkedHashMap<>();
                    for (String name : List.of("id", "model", "version", "finished", "correct")) report.put(name, row.getObject(name));
                    report.put("at", row.getObject("at", java.time.OffsetDateTime.class).toInstant());
                    report.put("settings", json.readTree(row.getString("settings")));
                    return report;
                }).list();
    }

    public List<Map<String, Object>> runs(String id) {
        return jdbc.sql("""
                SELECT id, strategy, status, failure, input_tokens AS "inputTokens", cache_read_tokens AS "cachedTokens",
                       output_tokens AS "outputTokens", tool_calls AS "toolCalls", cost_usd AS cost,
                       CAST(extract(epoch FROM finished_at - started_at) AS float8) AS seconds, diagnosis, score
                FROM investigation WHERE score -> 'report' ->> 'id' = :id ORDER BY created_at
                """).param("id", id).query((row, n) -> {
                    Map<String, Object> run = new LinkedHashMap<>();
                    for (String name : List.of("id", "strategy", "status", "failure", "inputTokens", "cachedTokens", "outputTokens",
                            "toolCalls", "cost", "seconds")) run.put(name, row.getObject(name));
                    String diagnosis = row.getString("diagnosis");
                    run.put("diagnosis", diagnosis == null ? null : json.readTree(diagnosis));
                    run.put("score", json.readTree(row.getString("score")));
                    return run;
                }).list();
    }
}
