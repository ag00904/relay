-- Subscribers that receive webhooks.
CREATE TABLE endpoint (
    id          UUID PRIMARY KEY,
    url         TEXT        NOT NULL,
    secret      TEXT        NOT NULL,
    event_types TEXT[]      NOT NULL,
    active      BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Events published by producers. idempotency_key makes retried publishes safe.
CREATE TABLE event (
    id              UUID PRIMARY KEY,
    type            TEXT        NOT NULL,
    payload         JSONB       NOT NULL,
    idempotency_key TEXT UNIQUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One row per (event, endpoint): this table is the job queue.
CREATE TABLE delivery (
    id               UUID PRIMARY KEY,
    event_id         UUID        NOT NULL REFERENCES event (id),
    endpoint_id      UUID        NOT NULL REFERENCES endpoint (id),
    status           TEXT        NOT NULL CHECK (status IN ('PENDING', 'IN_FLIGHT', 'RETRY', 'DELIVERED', 'DEAD')),
    attempts         INT         NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_token      UUID,
    lease_until      TIMESTAMPTZ,
    last_status_code INT,
    last_error       TEXT,
    delivered_at     TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (event_id, endpoint_id)
);

-- Partial indexes keep the worker's polling query fast as delivered rows pile up.
CREATE INDEX delivery_due_idx   ON delivery (next_attempt_at) WHERE status IN ('PENDING', 'RETRY');
CREATE INDEX delivery_lease_idx ON delivery (lease_until)     WHERE status = 'IN_FLIGHT';
CREATE INDEX delivery_event_idx ON delivery (event_id);

-- Audit trail of every HTTP attempt.
CREATE TABLE delivery_attempt (
    id           BIGSERIAL PRIMARY KEY,
    delivery_id  UUID        NOT NULL REFERENCES delivery (id),
    attempt_no   INT         NOT NULL,
    status_code  INT,
    error        TEXT,
    duration_ms  BIGINT      NOT NULL,
    attempted_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX delivery_attempt_delivery_idx ON delivery_attempt (delivery_id);
