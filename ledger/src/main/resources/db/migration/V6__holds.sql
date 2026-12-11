-- Holds (spec 2.1 and 2.2 invariant 5): money set aside for a payment in progress.
-- available = balance - held, and it is the AVAILABLE amount that must not go negative.

ALTER TABLE ledger.account_balances
    ADD COLUMN held_minor numeric(78, 0) NOT NULL DEFAULT 0 CHECK (held_minor >= 0);

ALTER TABLE ledger.account_balances
    DROP CONSTRAINT account_balances_non_negative;
ALTER TABLE ledger.account_balances
    ADD CONSTRAINT account_balances_available_non_negative
        CHECK (allow_negative OR balance_minor - held_minor >= 0);

CREATE TABLE ledger.holds (
    id                 uuid           PRIMARY KEY,
    account_id         uuid           NOT NULL,
    amount_minor       numeric(78, 0) NOT NULL CHECK (amount_minor > 0),
    currency           text           NOT NULL,
    status             text           NOT NULL CHECK (status IN ('ACTIVE', 'CAPTURED', 'RELEASED', 'EXPIRED')),
    expires_at         timestamptz    NOT NULL,
    created_at         timestamptz    NOT NULL DEFAULT now(),
    closed_at          timestamptz,
    capture_journal_id uuid           UNIQUE REFERENCES ledger.journals (id),

    FOREIGN KEY (account_id, currency) REFERENCES ledger.accounts (id, currency),
    CHECK ((status = 'ACTIVE') = (closed_at IS NULL)),
    CHECK ((status = 'CAPTURED') = (capture_journal_id IS NOT NULL))
);

CREATE INDEX holds_due ON ledger.holds (expires_at) WHERE status = 'ACTIVE';
CREATE INDEX holds_account_active ON ledger.holds (account_id) WHERE status = 'ACTIVE';

-- A hold is closed once. After that nothing about it may change.
CREATE FUNCTION ledger.assert_hold_open() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF OLD.status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'hold % is already closed (%)', OLD.id, OLD.status USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER holds_closed_is_final
    BEFORE UPDATE ON ledger.holds
    FOR EACH ROW EXECUTE FUNCTION ledger.assert_hold_open();

CREATE TRIGGER holds_no_delete
    BEFORE DELETE ON ledger.holds
    FOR EACH ROW EXECUTE FUNCTION ledger.reject_modification();

GRANT SELECT, INSERT ON ledger.holds TO omnipay_runtime;
GRANT UPDATE (status, closed_at, capture_journal_id) ON ledger.holds TO omnipay_runtime;
GRANT UPDATE (held_minor) ON ledger.account_balances TO omnipay_runtime;
