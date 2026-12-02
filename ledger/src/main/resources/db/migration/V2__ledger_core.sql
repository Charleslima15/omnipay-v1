-- Ledger core (spec section 2). Owned by the ledger module.
-- The database enforces the invariants itself, so a bug in application code cannot corrupt the books.

-- ---------------------------------------------------------------------------------------------
-- Currencies: scale = number of minor-unit decimals (spec 2.1)
-- ---------------------------------------------------------------------------------------------
CREATE TABLE ledger.currencies (
    code  text     PRIMARY KEY,
    scale smallint NOT NULL CHECK (scale BETWEEN 0 AND 18),
    kind  text     NOT NULL CHECK (kind IN ('FIAT', 'STABLECOIN', 'CRYPTO'))
);

INSERT INTO ledger.currencies (code, scale, kind) VALUES
    ('NGN', 2,  'FIAT'),
    ('KES', 2,  'FIAT'),
    ('ZAR', 2,  'FIAT'),
    ('GHS', 2,  'FIAT'),
    ('TZS', 2,  'FIAT'),
    ('XAF', 0,  'FIAT'),
    ('USD', 2,  'FIAT'),
    ('USDC', 6, 'STABLECOIN'),
    ('ETH', 18, 'CRYPTO');

-- ---------------------------------------------------------------------------------------------
-- Accounts: typed, one currency each, explicit about going negative
-- ---------------------------------------------------------------------------------------------
CREATE TABLE ledger.accounts (
    id             uuid        PRIMARY KEY,
    account_type   text        NOT NULL CHECK (account_type IN ('ASSET', 'LIABILITY', 'REVENUE', 'EXPENSE', 'EQUITY')),
    purpose        text        NOT NULL CHECK (purpose IN ('WALLET', 'ESCROW', 'FEES', 'PROVIDER_CLEARING', 'FX', 'ROUNDING')),
    currency       text        NOT NULL REFERENCES ledger.currencies (code),
    allow_negative boolean     NOT NULL DEFAULT false,
    created_at     timestamptz NOT NULL DEFAULT now(),
    -- lets entries prove their currency matches their account (see the foreign key on entries)
    UNIQUE (id, currency)
);

-- ---------------------------------------------------------------------------------------------
-- Journals: one per business event. Corrections point at the journal they reverse.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE ledger.journals (
    id          uuid        PRIMARY KEY,
    reversal_of uuid        REFERENCES ledger.journals (id),
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- A journal can be reversed at most once.
CREATE UNIQUE INDEX journals_one_reversal ON ledger.journals (reversal_of) WHERE reversal_of IS NOT NULL;

-- ---------------------------------------------------------------------------------------------
-- Entries: immutable debit/credit lines with a per-account hash chain
-- ---------------------------------------------------------------------------------------------
CREATE TABLE ledger.entries (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    journal_id   uuid        NOT NULL REFERENCES ledger.journals (id),
    account_id   uuid        NOT NULL,
    account_seq  bigint      NOT NULL CHECK (account_seq >= 1),
    side         text        NOT NULL CHECK (side IN ('DEBIT', 'CREDIT')),
    amount_minor numeric(78, 0) NOT NULL CHECK (amount_minor > 0),
    currency     text        NOT NULL,
    posted_at    timestamptz NOT NULL,
    prev_hash    bytea       NOT NULL CHECK (octet_length(prev_hash) = 32),
    entry_hash   bytea       NOT NULL CHECK (octet_length(entry_hash) = 32),

    -- An entry's currency must equal its account's currency.
    FOREIGN KEY (account_id, currency) REFERENCES ledger.accounts (id, currency),
    -- Two writers racing for the same sequence number: exactly one wins.
    UNIQUE (account_id, account_seq)
);

CREATE INDEX entries_journal_idx ON ledger.entries (journal_id);

-- ---------------------------------------------------------------------------------------------
-- Invariant 1: balanced journals. Checked at COMMIT, so all lines of a journal can be inserted first.
-- For each journal and currency, total debits must equal total credits.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION ledger.assert_journal_balanced() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF EXISTS (SELECT 1
               FROM ledger.entries e
               WHERE e.journal_id = NEW.journal_id
               GROUP BY e.currency
               HAVING SUM(CASE WHEN e.side = 'DEBIT' THEN e.amount_minor ELSE -e.amount_minor END) <> 0) THEN
        RAISE EXCEPTION 'journal % is not balanced', NEW.journal_id USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER entries_journal_balanced
    AFTER INSERT ON ledger.entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger.assert_journal_balanced();

-- ---------------------------------------------------------------------------------------------
-- Invariant 3 (part): the chain must link up. Each new entry must have the next sequence number and
-- carry the previous entry's hash. (Recomputing the hash itself is the verifier's job.)
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION ledger.assert_chain_link() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    last_seq  bigint;
    last_hash bytea;
BEGIN
    SELECT e.account_seq, e.entry_hash
    INTO last_seq, last_hash
    FROM ledger.entries e
    WHERE e.account_id = NEW.account_id
    ORDER BY e.account_seq DESC
    LIMIT 1;

    IF last_seq IS NULL THEN
        IF NEW.account_seq <> 1 OR NEW.prev_hash <> decode(repeat('00', 32), 'hex') THEN
            RAISE EXCEPTION 'first entry of account % must have seq 1 and the genesis prev_hash', NEW.account_id
                USING ERRCODE = '23514';
        END IF;
    ELSE
        IF NEW.account_seq <> last_seq + 1 OR NEW.prev_hash <> last_hash THEN
            RAISE EXCEPTION 'entry for account % breaks the hash chain (expected seq %)', NEW.account_id, last_seq + 1
                USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER entries_chain_link
    BEFORE INSERT ON ledger.entries
    FOR EACH ROW EXECUTE FUNCTION ledger.assert_chain_link();

-- ---------------------------------------------------------------------------------------------
-- Invariant 2: append-only. No UPDATE, DELETE or TRUNCATE on entries or journals.
-- (Role grants limiting the service role to INSERT and SELECT come when database roles are set up.)
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION ledger.reject_modification() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'ledger.% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER entries_append_only
    BEFORE UPDATE OR DELETE ON ledger.entries
    FOR EACH ROW EXECUTE FUNCTION ledger.reject_modification();

CREATE TRIGGER entries_no_truncate
    BEFORE TRUNCATE ON ledger.entries
    FOR EACH STATEMENT EXECUTE FUNCTION ledger.reject_modification();

CREATE TRIGGER journals_append_only
    BEFORE UPDATE OR DELETE ON ledger.journals
    FOR EACH ROW EXECUTE FUNCTION ledger.reject_modification();

CREATE TRIGGER journals_no_truncate
    BEFORE TRUNCATE ON ledger.journals
    FOR EACH STATEMENT EXECUTE FUNCTION ledger.reject_modification();
