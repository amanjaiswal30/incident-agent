-- Runs at every start, after init.sql has created the first tables, and brings any older database up to date.
-- Every statement must be safe to repeat. Passwords come from psql variables, so changing one takes a restart.
SET client_min_messages = warning;

-- One role per service, each with only what it needs.
SELECT 'CREATE ROLE gateway LOGIN' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'gateway') \gexec
SELECT 'CREATE ROLE tools LOGIN' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'tools') \gexec
ALTER ROLE agent PASSWORD :'agent_password';
ALTER ROLE gateway PASSWORD :'gateway_password';
SELECT 'CREATE ROLE langgraph LOGIN' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'langgraph') \gexec
ALTER ROLE tools PASSWORD :'tools_password';
ALTER ROLE langgraph PASSWORD :'langgraph_password';

ALTER TABLE investigation
    -- Both are part of input_tokens.
    ADD COLUMN IF NOT EXISTS cache_read_tokens  INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS cache_write_tokens INT NOT NULL DEFAULT 0,
    -- At the prices of that day. NULL if the model's price isn't known.
    ADD COLUMN IF NOT EXISTS cost_usd           NUMERIC(14, 8),
    -- The table is also the queue. A run belongs to the copy of agent-service that holds its lease.
    ADD COLUMN IF NOT EXISTS options            JSONB NOT NULL
        DEFAULT '{"useKnowledge": true, "useLessons": true, "proposeActions": true}',
    ADD COLUMN IF NOT EXISTS created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN IF NOT EXISTS attempts           INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS leased_by          TEXT,
    ADD COLUMN IF NOT EXISTS lease_until        TIMESTAMPTZ;
-- One open investigation per alert, whatever it is waiting for.
CREATE UNIQUE INDEX IF NOT EXISTS open_investigation_per_alert ON investigation (alert_key) WHERE finished_at IS NULL;
DROP INDEX IF EXISTS one_open_investigation_per_alert;
CREATE INDEX IF NOT EXISTS investigation_open_idx ON investigation (status, created_at) WHERE finished_at IS NULL;
CREATE INDEX IF NOT EXISTS investigation_started_idx ON investigation (started_at);
-- For retention.
GRANT DELETE ON investigation, step TO agent;

ALTER TABLE approval ADD COLUMN IF NOT EXISTS decided_at TIMESTAMPTZ;

-- One row. In the database and not in a cache, because losing it would turn it off.
CREATE TABLE IF NOT EXISTS kill_switch (
    id         BOOLEAN PRIMARY KEY DEFAULT true CHECK (id),
    is_on      BOOLEAN     NOT NULL,
    changed_by TEXT,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO kill_switch (is_on) VALUES (false) ON CONFLICT DO NOTHING;

GRANT SELECT, INSERT, UPDATE ON approval TO gateway;
GRANT SELECT, UPDATE ON kill_switch TO gateway;
GRANT SELECT, INSERT, DELETE ON knowledge_chunk TO tools;
-- To see what every session is waiting for. It can't read table contents.
GRANT pg_monitor TO tools;

-- What became of a proposed action, and further rounds of the same incident. FollowUps.java explains the states.
ALTER TABLE investigation
    ADD COLUMN IF NOT EXISTS follow_up    TEXT,
    ADD COLUMN IF NOT EXISTS follow_up_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS clear_since  TIMESTAMPTZ,
    -- The first round. NULL in the first round itself.
    ADD COLUMN IF NOT EXISTS incident_id  UUID,
    ADD COLUMN IF NOT EXISTS round        INT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS investigation_follow_up_idx ON investigation (follow_up_at)
    WHERE follow_up IN ('WAITING_FOR_APPROVAL', 'VERIFYING');
CREATE INDEX IF NOT EXISTS investigation_incident_idx ON investigation (incident_id) WHERE incident_id IS NOT NULL;
-- One incident pages a team once.
CREATE UNIQUE INDEX IF NOT EXISTS one_page_per_team ON approval (investigation_id, (CAST(args AS json) ->> 'team'))
    WHERE tool = 'page_team';

-- Sources that didn't answer, while the investigation runs and after it. NULL if all of them did.
ALTER TABLE investigation ADD COLUMN IF NOT EXISTS degraded TEXT;
-- Whether each source answers, and whether the on-call team was told. SourceWatch.java uses it.
CREATE TABLE IF NOT EXISTS source_status (
    source      TEXT PRIMARY KEY,
    reason      TEXT,
    -- NULL while it answers.
    down_since  TIMESTAMPTZ,
    checked_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    notice_id   UUID,
    notice_sent BOOLEAN NOT NULL DEFAULT false
);
GRANT SELECT, INSERT, UPDATE, DELETE ON source_status TO agent;

-- The result of a comparison with a known answer: {"case", "correct", "confidentlyWrong"}. NULL if nobody compared it.
ALTER TABLE investigation ADD COLUMN IF NOT EXISTS score JSONB;
CREATE INDEX IF NOT EXISTS investigation_created_idx ON investigation (created_at);

-- langgraph-agent has the same tables in a schema of its own, so the two agents never see each other's work. LangGraph adds its own
-- tables for checkpoints. LIKE copies only what a table has when it is created: a new column above needs a line here as well.
CREATE SCHEMA IF NOT EXISTS langgraph AUTHORIZATION langgraph;
CREATE TABLE IF NOT EXISTS langgraph.investigation (LIKE investigation INCLUDING ALL);
CREATE TABLE IF NOT EXISTS langgraph.step (LIKE step INCLUDING ALL);
CREATE TABLE IF NOT EXISTS langgraph.lesson (LIKE lesson INCLUDING ALL);
CREATE TABLE IF NOT EXISTS langgraph.source_status (LIKE source_status INCLUDING ALL);
GRANT SELECT, INSERT, UPDATE, DELETE ON langgraph.investigation, langgraph.step, langgraph.lesson, langgraph.source_status TO langgraph;
