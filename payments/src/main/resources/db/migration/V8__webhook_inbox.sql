-- Incoming provider messages (spec 3.4). Stored first, processed later.

CREATE TABLE payments.webhook_inbox (
    id              bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    rail            text        NOT NULL,
    event_id        text        NOT NULL,
    payment_id      uuid        NOT NULL,
    body            bytea       NOT NULL,
    status          text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PROCESSED', 'DEAD')),
    attempts        integer     NOT NULL DEFAULT 0,
    received_at     timestamptz NOT NULL,
    next_attempt_at timestamptz NOT NULL,
    processed_at    timestamptz,
    -- The same event delivered twice is stored once.
    UNIQUE (rail, event_id)
);

CREATE INDEX webhook_inbox_due ON payments.webhook_inbox (next_attempt_at) WHERE status = 'PENDING';

ALTER TABLE payments.payment_events DROP CONSTRAINT payment_events_cause_check;
ALTER TABLE payments.payment_events
    ADD CONSTRAINT payment_events_cause_check CHECK (cause IN ('API', 'PROVIDER', 'RECONCILIATION', 'WEBHOOK'));

GRANT SELECT, INSERT ON payments.webhook_inbox TO omnipay_runtime;
GRANT UPDATE (status, attempts, next_attempt_at, processed_at) ON payments.webhook_inbox TO omnipay_runtime;
