-- Payments, their history, outgoing events and idempotency records (spec section 3).
-- No foreign keys into other modules' schemas.

CREATE TABLE payments.payments (
    id                 uuid           PRIMARY KEY,
    merchant_id        uuid           NOT NULL,
    payer_reference    text           NOT NULL,
    amount_minor       numeric(78, 0) NOT NULL CHECK (amount_minor > 0),
    currency           text           NOT NULL,
    status             text           NOT NULL CHECK (status IN (
        'CREATED', 'REQUIRES_ACTION', 'PROCESSING', 'AUTHORIZED', 'CAPTURED', 'SETTLED', 'FAILED', 'EXPIRED',
        'CANCELED', 'UNKNOWN', 'REFUND_PENDING', 'PARTIALLY_REFUNDED', 'REFUNDED', 'DISPUTED', 'DISPUTE_WON',
        'DISPUTE_LOST', 'MANUAL_REVIEW')),
    rail               text           NOT NULL,
    provider_reference text,
    version            bigint         NOT NULL DEFAULT 0,
    created_at         timestamptz    NOT NULL,
    updated_at         timestamptz    NOT NULL,
    -- A duplicate callback cannot attach one provider transaction to two payments.
    UNIQUE (rail, provider_reference)
);

CREATE INDEX payments_open ON payments.payments (updated_at)
    WHERE status IN ('CREATED', 'REQUIRES_ACTION', 'PROCESSING', 'UNKNOWN');

CREATE TABLE payments.payment_events (
    id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id  uuid        NOT NULL REFERENCES payments.payments (id),
    from_status text,
    to_status   text        NOT NULL,
    cause       text        NOT NULL CHECK (cause IN ('API', 'PROVIDER', 'RECONCILIATION')),
    detail      text,
    occurred_at timestamptz NOT NULL
);

CREATE INDEX payment_events_by_payment ON payments.payment_events (payment_id, id);

CREATE FUNCTION payments.reject_modification() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'payments.% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER payment_events_append_only
    BEFORE UPDATE OR DELETE ON payments.payment_events
    FOR EACH ROW EXECUTE FUNCTION payments.reject_modification();

-- Events waiting to be published. Written in the same transaction as the change they describe.
CREATE TABLE payments.outbox (
    id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    aggregate_id uuid        NOT NULL,
    event_type   text        NOT NULL,
    payload      jsonb       NOT NULL,
    created_at   timestamptz NOT NULL,
    published_at timestamptz
);

CREATE TABLE payments.idempotency_keys (
    merchant_id     uuid        NOT NULL,
    idem_key        text        NOT NULL,
    request_hash    text        NOT NULL,
    status          text        NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    payment_id      uuid        REFERENCES payments.payments (id),
    response_status integer,
    response_body   text,
    locked_until    timestamptz NOT NULL,
    expires_at      timestamptz NOT NULL,
    PRIMARY KEY (merchant_id, idem_key)
);

GRANT USAGE ON SCHEMA payments TO omnipay_runtime;
GRANT SELECT, INSERT ON payments.payments, payments.payment_events, payments.outbox TO omnipay_runtime;
GRANT UPDATE (status, provider_reference, version, updated_at) ON payments.payments TO omnipay_runtime;
GRANT UPDATE (published_at) ON payments.outbox TO omnipay_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON payments.idempotency_keys TO omnipay_runtime;
