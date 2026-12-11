-- Merchants and the keys their servers use to call the API.

CREATE TABLE identity.merchants (
    id         uuid        PRIMARY KEY,
    name       text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE identity.api_keys (
    -- The public half of a key: safe to show and log, used to find the row.
    key_id      text        PRIMARY KEY,
    merchant_id uuid        NOT NULL REFERENCES identity.merchants (id),
    -- SHA-256 of the secret half. The secret itself is never stored.
    secret_hash bytea       NOT NULL CHECK (octet_length(secret_hash) = 32),
    created_at  timestamptz NOT NULL DEFAULT now(),
    revoked_at  timestamptz
);

CREATE INDEX api_keys_by_merchant ON identity.api_keys (merchant_id);

GRANT USAGE ON SCHEMA identity TO omnipay_runtime;
GRANT SELECT, INSERT ON identity.merchants, identity.api_keys TO omnipay_runtime;
GRANT UPDATE (revoked_at) ON identity.api_keys TO omnipay_runtime;
