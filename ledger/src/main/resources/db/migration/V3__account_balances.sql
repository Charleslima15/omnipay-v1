-- Running balance and chain head for each account (spec 2.1 and 2.2 invariant 5).
-- Derived from ledger.entries and kept for speed. Its row is also the per-account lock used when posting.

-- Lets the balance row prove that its copy of allow_negative matches the account.
ALTER TABLE ledger.accounts
    ADD CONSTRAINT accounts_id_allow_negative UNIQUE (id, allow_negative);

CREATE TABLE ledger.account_balances (
    account_id     uuid           PRIMARY KEY,
    allow_negative boolean        NOT NULL,
    balance_minor  numeric(78, 0) NOT NULL DEFAULT 0,
    last_seq       bigint         NOT NULL DEFAULT 0 CHECK (last_seq >= 0),
    last_hash      bytea          NOT NULL CHECK (octet_length(last_hash) = 32),

    FOREIGN KEY (account_id, allow_negative) REFERENCES ledger.accounts (id, allow_negative),
    CONSTRAINT account_balances_non_negative CHECK (allow_negative OR balance_minor >= 0)
);
