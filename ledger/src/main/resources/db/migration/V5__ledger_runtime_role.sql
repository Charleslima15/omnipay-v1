-- Least privilege (spec 2.2): the running application may add and read ledger history, never rewrite it.
-- Migrations are run by the schema owner. The application logs in as a member of omnipay_runtime.

-- Roles belong to the whole database server, not one database, so only create it if missing.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'omnipay_runtime') THEN
        CREATE ROLE omnipay_runtime NOLOGIN;
    END IF;
END;
$$;

GRANT USAGE ON SCHEMA ledger TO omnipay_runtime;

GRANT SELECT ON ledger.currencies TO omnipay_runtime;
GRANT SELECT, INSERT ON ledger.accounts, ledger.journals, ledger.entries, ledger.checkpoints TO omnipay_runtime;

-- Balances are the one thing that changes, and only these three columns of it.
GRANT SELECT, INSERT ON ledger.account_balances TO omnipay_runtime;
GRANT UPDATE (balance_minor, last_seq, last_hash) ON ledger.account_balances TO omnipay_runtime;

-- LOCK TABLE needs UPDATE rights, which we will not give on ledger.checkpoints. This table holds no
-- data and exists only to be locked.
CREATE TABLE ledger.checkpoint_lock (unused boolean);
GRANT SELECT, UPDATE ON ledger.checkpoint_lock TO omnipay_runtime;

-- Waiting for in-flight inserts needs a lock on ledger.entries. This function runs with its owner's
-- rights (SECURITY DEFINER) and does only that, so the application gets no broader permission.
CREATE FUNCTION ledger.settled_entry_id() RETURNS bigint
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp AS
$$
BEGIN
    LOCK TABLE ledger.entries IN SHARE MODE;
    RETURN (SELECT coalesce(max(id), 0) FROM ledger.entries);
END;
$$;

REVOKE ALL ON FUNCTION ledger.settled_entry_id() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ledger.settled_entry_id() TO omnipay_runtime;
