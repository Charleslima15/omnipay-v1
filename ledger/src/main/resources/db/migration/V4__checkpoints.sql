-- Signed Merkle checkpoints over batches of entries (spec 2.1 and 2.2 invariant 4).
CREATE TABLE ledger.checkpoints (
    number          bigint      PRIMARY KEY CHECK (number >= 1),
    first_entry_id  bigint      NOT NULL,
    last_entry_id   bigint      NOT NULL,
    entry_count     bigint      NOT NULL CHECK (entry_count > 0),
    merkle_root     bytea       NOT NULL CHECK (octet_length(merkle_root) = 32),
    previous_digest bytea       NOT NULL CHECK (octet_length(previous_digest) = 32),
    created_at      timestamptz NOT NULL,
    key_id          text        NOT NULL,
    signature       text        NOT NULL,
    location        text        NOT NULL,
    CHECK (last_entry_id >= first_entry_id)
);

CREATE TRIGGER checkpoints_append_only
    BEFORE UPDATE OR DELETE ON ledger.checkpoints
    FOR EACH ROW EXECUTE FUNCTION ledger.reject_modification();

CREATE TRIGGER checkpoints_no_truncate
    BEFORE TRUNCATE ON ledger.checkpoints
    FOR EACH STATEMENT EXECUTE FUNCTION ledger.reject_modification();
