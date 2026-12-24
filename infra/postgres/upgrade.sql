-- Runs at every start, after init.sql has created the tables. New columns go here, so a database that already holds
-- investigations and lessons gets them too. Every statement must be safe to repeat.
SET client_min_messages = warning;

ALTER TABLE investigation
    -- Both are part of input_tokens.
    ADD COLUMN IF NOT EXISTS cache_read_tokens  INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS cache_write_tokens INT NOT NULL DEFAULT 0,
    -- At the prices of that day. NULL if the model's price isn't known.
    ADD COLUMN IF NOT EXISTS cost_usd           NUMERIC(14, 8);
