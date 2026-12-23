CREATE EXTENSION IF NOT EXISTS vector;

-- Demo system. order-worker logs in as "worker"; everything else uses the owner, "demo".
CREATE ROLE worker LOGIN PASSWORD 'worker';

CREATE TABLE orders (
    order_id    UUID PRIMARY KEY,
    customer_id TEXT           NOT NULL,
    amount      NUMERIC(12, 2) NOT NULL,
    payment_ref TEXT           NOT NULL,
    placed_at   TIMESTAMPTZ    NOT NULL,
    CONSTRAINT orders_payment_ref_key UNIQUE (payment_ref)
);

CREATE TABLE order_history (
    id          BIGSERIAL PRIMARY KEY,
    customer_id TEXT           NOT NULL,
    amount      NUMERIC(12, 2) NOT NULL,
    note        TEXT           NOT NULL
);
INSERT INTO order_history (customer_id, amount, note)
SELECT 'customer-' || (n % 100000), (n % 200) + 1, repeat('x', 120) FROM generate_series(1, 1500000) AS n;
CREATE INDEX order_history_customer_id_idx ON order_history (customer_id);
ANALYZE order_history;

-- The sleep stands in for an expensive join, which is why profiles are cached.
CREATE FUNCTION build_customer_profile(id TEXT) RETURNS TEXT LANGUAGE plpgsql AS $$
BEGIN
    PERFORM pg_sleep(0.08);
    RETURN id || ':' || repeat('p', 20000);
END $$;

GRANT SELECT, INSERT ON orders TO worker;
GRANT SELECT ON order_history TO worker;

-- Agent.
CREATE TABLE investigation (
    id             UUID PRIMARY KEY,
    alert          JSONB       NOT NULL,
    alert_key      TEXT        NOT NULL,
    strategy       TEXT        NOT NULL,
    status         TEXT        NOT NULL,
    diagnosis      JSONB,
    failure        TEXT,
    model          TEXT        NOT NULL,
    prompt_version TEXT        NOT NULL,
    input_tokens   INT         NOT NULL DEFAULT 0,
    output_tokens  INT         NOT NULL DEFAULT 0,
    tool_calls     INT         NOT NULL DEFAULT 0,
    started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ
);
-- One open investigation per alert, even if the webhook is delivered twice at once.
CREATE UNIQUE INDEX one_open_investigation_per_alert ON investigation (alert_key)
    WHERE status IN ('RUNNING', 'WAITING_FOR_PERMISSION');

CREATE TABLE step (
    investigation_id UUID        NOT NULL REFERENCES investigation (id),
    seq              INT         NOT NULL,
    kind             TEXT        NOT NULL,
    name             TEXT        NOT NULL,
    evidence_id      TEXT,
    request          TEXT,
    response         TEXT,
    latency_ms       INT         NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (investigation_id, seq)
);

-- Gateway.
CREATE TABLE approval (
    id               UUID PRIMARY KEY,
    investigation_id TEXT        NOT NULL,
    tool             TEXT        NOT NULL,
    args             TEXT        NOT NULL,
    args_hash        TEXT        NOT NULL,
    status           TEXT        NOT NULL,
    decided_by       TEXT,
    result           TEXT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at       TIMESTAMPTZ NOT NULL,
    UNIQUE (investigation_id, args_hash)
);

-- Mistakes a person confirmed. Shown to later investigations of the same alert.
CREATE TABLE lesson (
    investigation_id UUID PRIMARY KEY REFERENCES investigation (id),
    alert_name       TEXT        NOT NULL,
    concluded        TEXT        NOT NULL,
    actual           TEXT        NOT NULL,
    correct          BOOLEAN     NOT NULL,
    note             TEXT        NOT NULL,
    person           TEXT        NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX lesson_alert_idx ON lesson (alert_name) WHERE NOT correct;

-- The agent can write its own records but not approvals, so it can't approve its own actions.
CREATE ROLE agent LOGIN PASSWORD 'agent';
GRANT SELECT, INSERT, UPDATE ON investigation TO agent;
GRANT SELECT, INSERT ON step TO agent;
GRANT SELECT, INSERT, UPDATE ON lesson TO agent;

-- Runbook search. No fixed vector size, so any embedding model works.
CREATE TABLE knowledge_chunk (
    id        TEXT PRIMARY KEY,
    source    TEXT NOT NULL,
    title     TEXT NOT NULL,
    content   TEXT NOT NULL,
    embedding VECTOR,
    words     TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', title || ' ' || content)) STORED
);
CREATE INDEX knowledge_chunk_words_idx ON knowledge_chunk USING gin (words);
