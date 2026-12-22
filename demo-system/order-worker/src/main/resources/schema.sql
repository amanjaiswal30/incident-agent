CREATE TABLE IF NOT EXISTS orders (
    order_id    UUID PRIMARY KEY,
    customer_id TEXT           NOT NULL,
    amount      NUMERIC(12, 2) NOT NULL,
    placed_at   TIMESTAMPTZ    NOT NULL
);
