package dev.incidentagent.agent.report;

import dev.incidentagent.agent.config.AgentProperties;
import dev.incidentagent.agent.store.InvestigationStore;
import java.math.BigDecimal;
import java.sql.Types;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Cost, time and accuracy over many investigations. It only counts what is stored anyway, so it needs no service or
 * database of its own.
 */
@Repository
public class Analytics {

    public static final int MAX_DAYS = 365;

    /** Every query starts from the same investigations, so the numbers on one page always agree. */
    private static final String RUNS = """
            WITH run AS (
                SELECT *, extract(epoch FROM finished_at - started_at) AS seconds FROM investigation
                WHERE created_at > now() - make_interval(days => :days)
                  AND coalesce(CAST(options ->> 'proposeActions' AS boolean), true) <> :evaluations
            )
            """;
    /** Investigator writes the token counts of each model call into the step. */
    private static final String TOKENS = """
            , call AS (
                SELECT row_number() OVER (PARTITION BY s.investigation_id ORDER BY s.seq) AS nth, s.latency_ms,
                       regexp_match(s.request, '(\\d+) input tokens \\((\\d+) from the cache\\), (\\d+) output') AS n
                FROM step s JOIN run ON run.id = s.investigation_id WHERE s.kind = 'MODEL_CALL'
            )
            """;

    private final JdbcClient jdbc;
    private final InvestigationStore store;
    private final AgentProperties properties;

    public Analytics(JdbcClient jdbc, InvestigationStore store, AgentProperties properties) {
        this.jdbc = jdbc;
        this.store = store;
        this.properties = properties;
    }

    /** @param zone the reader's time zone, because a day starts at midnight there */
    public Map<String, Object> of(int days, boolean evaluations, ZoneId zone) {
        var all = new LinkedHashMap<String, Object>();
        all.put("totals", rows(days, evaluations, zone, """
                SELECT count(*) AS runs, count(finished_at) AS finished,
                       count(*) FILTER (WHERE status = 'DIAGNOSED') AS diagnosed,
                       count(*) FILTER (WHERE status = 'INSUFFICIENT_EVIDENCE') AS "notEnough",
                       count(*) FILTER (WHERE status = 'FAILED') AS failed,
                       count(*) FILTER (WHERE follow_up = 'RESOLVED') AS resolved,
                       count(*) FILTER (WHERE degraded IS NOT NULL) AS degraded,
                       coalesce(sum(cost_usd), 0) AS cost,
                       count(*) FILTER (WHERE cost_usd IS NULL AND input_tokens > 0) AS "unknownCost",
                       coalesce(sum(input_tokens), 0) AS input, coalesce(sum(cache_read_tokens), 0) AS cached,
                       coalesce(sum(output_tokens), 0) AS output,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY seconds) FILTER (WHERE input_tokens > 0) AS "medianSeconds",
                       percentile_cont(0.95) WITHIN GROUP (ORDER BY seconds) FILTER (WHERE input_tokens > 0) AS "slowSeconds",
                       count(*) FILTER (WHERE input_tokens > 0) AS "withModel",
                       (SELECT count(*) FROM lesson l JOIN run r ON r.id = l.investigation_id) AS judged,
                       (SELECT count(*) FROM lesson l JOIN run r ON r.id = l.investigation_id WHERE l.correct) AS "judgedRight",
                       count(score) AS scored, count(*) FILTER (WHERE CAST(score ->> 'correct' AS boolean)) AS "scoredRight"
                FROM run
                """).get(0));
        all.put("periods", rows(days, evaluations, zone, """
                SELECT to_char(date_trunc(:unit, created_at AT TIME ZONE :zone), 'YYYY-MM-DD"T"HH24:MI') AS start,
                       count(*) AS runs, coalesce(sum(cost_usd), 0) AS cost, coalesce(sum(input_tokens + output_tokens), 0) AS tokens
                FROM run GROUP BY 1 ORDER BY 1
                """));
        all.put("modelCalls", rows(days, evaluations, zone, TOKENS + """
                SELECT nth, count(*) AS runs, round(avg(CAST(n[1] AS int))) AS input, round(avg(CAST(n[2] AS int))) AS cached,
                       round(avg(CAST(n[3] AS int))) AS output, round(avg(latency_ms)) AS ms
                FROM call WHERE n IS NOT NULL GROUP BY nth ORDER BY nth LIMIT 20
                """));
        all.put("tools", rows(days, evaluations, zone, """
                SELECT s.name, count(*) AS calls, round(avg(length(s.response))) AS characters, round(avg(s.latency_ms)) AS ms,
                       count(*) FILTER (WHERE s.response LIKE 'UNAVAILABLE: %') AS unanswered,
                       count(*) FILTER (WHERE EXISTS (SELECT FROM jsonb_array_elements(
                           CASE jsonb_typeof(run.diagnosis -> 'evidence') WHEN 'array' THEN run.diagnosis -> 'evidence' ELSE '[]' END) e
                           WHERE e ->> 'id' = s.evidence_id)) AS proof
                FROM step s JOIN run ON run.id = s.investigation_id WHERE s.kind = 'TOOL_CALL'
                GROUP BY s.name ORDER BY sum(length(s.response)) DESC NULLS LAST
                """));
        all.put("causes", rows(days, evaluations, zone, """
                SELECT coalesce(diagnosis ->> 'faultType', status) AS cause, count(*) AS runs
                FROM run WHERE finished_at IS NOT NULL GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 12
                """));
        // Different settings are different experiments, so they are never added up.
        all.put("versions", rows(days, evaluations, zone, """
                SELECT model, prompt_version AS version, strategy, count(*) AS runs, count(DISTINCT score ->> 'case') AS cases,
                       count(*) FILTER (WHERE CAST(score ->> 'correct' AS boolean)) AS "right",
                       count(*) FILTER (WHERE CAST(score ->> 'confidentlyWrong' AS boolean)) AS "confidentlyWrong",
                       CASE WHEN count(cost_usd) = count(*) THEN sum(cost_usd) END AS cost,
                       to_char(max(created_at) AT TIME ZONE :zone, 'YYYY-MM-DD HH24:MI') AS latest
                FROM run WHERE score IS NOT NULL GROUP BY 1, 2, 3 ORDER BY max(created_at) DESC LIMIT 20
                """));
        all.put("spentToday", store.spentSince(java.time.Duration.ofDays(1)));
        BigDecimal limit = properties.dailyBudgetUsd();
        all.put("dailyLimit", limit.signum() > 0 ? limit : null);
        return all;
    }

    private List<Map<String, Object>> rows(int days, boolean evaluations, ZoneId zone, String query) {
        return jdbc.sql(RUNS + query).param("days", days).param("evaluations", evaluations)
                .param("zone", zone.getId(), Types.VARCHAR).param("unit", days == 1 ? "hour" : "day", Types.VARCHAR)
                .query((row, n) -> {
                    var columns = row.getMetaData();
                    Map<String, Object> values = new LinkedHashMap<>();
                    for (int i = 1; i <= columns.getColumnCount(); i++) values.put(columns.getColumnLabel(i), row.getObject(i));
                    return values;
                }).list();
    }
}
