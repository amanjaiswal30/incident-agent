package dev.incidentagent.mcp;

import java.util.List;

/** What the tools server and the agent call each source. */
public final class SourceNames {

    public static final String LOGS = "Logs";
    public static final String KAFKA = "Kafka";
    public static final String PROMETHEUS = "Prometheus";
    public static final String CHANGES = "Change history";
    public static final String POSTGRES = "Postgres";
    public static final String ARTICLES = "Runbook articles";
    public static final List<String> ALL = List.of(LOGS, KAFKA, PROMETHEUS, CHANGES, POSTGRES, ARTICLES);

    private SourceNames() {
    }
}
