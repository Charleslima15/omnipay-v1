package com.omnipay.ledger.internal;

import com.omnipay.ledger.AccountType;
import com.omnipay.ledger.EntryLine;
import com.omnipay.ledger.Hash;
import com.omnipay.ledger.InsufficientFundsException;
import com.omnipay.ledger.JournalConflictException;
import com.omnipay.ledger.JournalDraft;
import com.omnipay.ledger.Ledger;
import com.omnipay.ledger.LedgerAccount;
import com.omnipay.ledger.LedgerEntry;
import com.omnipay.ledger.LedgerException;
import com.omnipay.ledger.Side;
import com.omnipay.ledger.UnknownAccountException;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Postgres-backed ledger. Concurrency is handled by locking each account's balance row
 * (SELECT ... FOR UPDATE), always in account-id order so two journals cannot deadlock each other.
 */
@Service
class JdbcLedger implements Ledger {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    JdbcLedger(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public void openAccount(LedgerAccount account) {
        transaction.executeWithoutResult(status -> {
            jdbc.update(
                    "insert into ledger.accounts (id, account_type, purpose, currency, allow_negative) values (?,?,?,?,?)",
                    account.id(), account.type().name(), account.purpose().name(), account.currency().name(),
                    account.allowNegative());
            jdbc.update("insert into ledger.account_balances (account_id, allow_negative, last_hash) values (?,?,?)",
                    account.id(), account.allowNegative(), Hash.GENESIS.bytes());
        });
    }

    @Override
    public List<LedgerEntry> post(JournalDraft journal) {
        return transaction.execute(status -> {
            if (!claimJournalId(journal)) {
                return replay(journal);
            }

            Map<UUID, AccountState> accounts = lockAccounts(journal);
            Instant postedAt = clock.instant();

            List<LedgerEntry> entries = new ArrayList<>();
            for (EntryLine line : journal.lines()) {
                entries.add(accounts.get(line.accountId()).apply(journal.journalId(), line, postedAt));
            }
            // Checked on the journal's net effect, before anything else is written.
            accounts.values().forEach(AccountState::requireSufficientFunds);

            entries.forEach(this::insertEntry);
            accounts.values().forEach(this::saveBalance);
            return List.copyOf(entries);
        });
    }

    @Override
    public Money balance(UUID accountId) {
        List<Money> found = jdbc.query(
                "select b.balance_minor, a.currency from ledger.account_balances b"
                        + " join ledger.accounts a on a.id = b.account_id where b.account_id = ?",
                (rs, row) -> new Money(minorUnits(rs, "balance_minor"), Currency.valueOf(rs.getString("currency"))),
                accountId);
        if (found.isEmpty()) {
            throw new UnknownAccountException(accountId);
        }
        return found.get(0);
    }

    @Override
    public List<LedgerEntry> entries(UUID accountId) {
        return jdbc.query("select * from ledger.entries where account_id = ? order by account_seq",
                (rs, row) -> toEntry(rs), accountId);
    }

    /**
     * Records the journal header. Returns false if the id is already taken. If another transaction is
     * posting the same id right now, Postgres makes this wait until that one finishes.
     */
    private boolean claimJournalId(JournalDraft journal) {
        try {
            return jdbc.update("insert into ledger.journals (id, reversal_of) values (?,?) on conflict (id) do nothing",
                    journal.journalId(), journal.reversalOf()) == 1;
        } catch (DuplicateKeyException e) {
            throw new LedgerException("Journal " + journal.reversalOf() + " has already been reversed", e);
        }
    }

    /** The journal id exists: return what was recorded if it is the same request, otherwise refuse. */
    private List<LedgerEntry> replay(JournalDraft journal) {
        List<LedgerEntry> recorded = jdbc.query("select * from ledger.entries where journal_id = ? order by id",
                (rs, row) -> toEntry(rs), journal.journalId());
        UUID reversalOf = jdbc.queryForObject("select reversal_of from ledger.journals where id = ?",
                UUID.class, journal.journalId());

        List<EntryLine> recordedLines = recorded.stream()
                .map(e -> new EntryLine(e.accountId(), e.side(), e.amount()))
                .toList();
        if (!recordedLines.equals(journal.lines()) || !Objects.equals(reversalOf, journal.reversalOf())) {
            throw new JournalConflictException(journal.journalId());
        }
        return recorded;
    }

    private Map<UUID, AccountState> lockAccounts(JournalDraft journal) {
        Map<UUID, AccountState> locked = new LinkedHashMap<>();
        journal.lines().stream()
                .map(EntryLine::accountId)
                .distinct()
                .sorted() // the same lock order for every transaction prevents deadlocks
                .forEach(id -> locked.put(id, lockAccount(id)));
        return locked;
    }

    private AccountState lockAccount(UUID accountId) {
        List<AccountState> found = jdbc.query(
                "select a.account_type, a.currency, b.allow_negative, b.balance_minor, b.last_seq, b.last_hash"
                        + " from ledger.account_balances b join ledger.accounts a on a.id = b.account_id"
                        + " where b.account_id = ? for update of b",
                (rs, row) -> new AccountState(
                        accountId,
                        AccountType.valueOf(rs.getString("account_type")),
                        Currency.valueOf(rs.getString("currency")),
                        rs.getBoolean("allow_negative"),
                        minorUnits(rs, "balance_minor"),
                        rs.getLong("last_seq"),
                        Hash.of(rs.getBytes("last_hash"))),
                accountId);
        if (found.isEmpty()) {
            throw new UnknownAccountException(accountId);
        }
        return found.get(0);
    }

    private void insertEntry(LedgerEntry e) {
        jdbc.update(
                "insert into ledger.entries (journal_id, account_id, account_seq, side, amount_minor, currency,"
                        + " posted_at, prev_hash, entry_hash) values (?,?,?,?,?,?,?,?,?)",
                e.journalId(), e.accountId(), e.accountSeq(), e.side().name(),
                new BigDecimal(e.amount().amountMinor()), e.amount().currency().name(),
                OffsetDateTime.ofInstant(e.postedAt(), ZoneOffset.UTC), e.prevHash().bytes(), e.hash().bytes());
    }

    private void saveBalance(AccountState account) {
        jdbc.update("update ledger.account_balances set balance_minor = ?, last_seq = ?, last_hash = ?"
                        + " where account_id = ?",
                new BigDecimal(account.balance), account.lastSeq, account.lastHash.bytes(), account.id);
    }

    private static LedgerEntry toEntry(ResultSet rs) throws SQLException {
        return new LedgerEntry(
                rs.getObject("journal_id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getLong("account_seq"),
                Side.valueOf(rs.getString("side")),
                new Money(minorUnits(rs, "amount_minor"), Currency.valueOf(rs.getString("currency"))),
                rs.getObject("posted_at", OffsetDateTime.class).toInstant(),
                Hash.of(rs.getBytes("prev_hash")),
                Hash.of(rs.getBytes("entry_hash")));
    }

    private static BigInteger minorUnits(ResultSet rs, String column) throws SQLException {
        return rs.getBigDecimal(column).toBigIntegerExact();
    }

    /** One locked account while a journal is being applied to it. */
    private static final class AccountState {
        private final UUID id;
        private final AccountType type;
        private final Currency currency;
        private final boolean allowNegative;
        private BigInteger balance;
        private long lastSeq;
        private Hash lastHash;

        AccountState(UUID id, AccountType type, Currency currency, boolean allowNegative,
                     BigInteger balance, long lastSeq, Hash lastHash) {
            this.id = id;
            this.type = type;
            this.currency = currency;
            this.allowNegative = allowNegative;
            this.balance = balance;
            this.lastSeq = lastSeq;
            this.lastHash = lastHash;
        }

        LedgerEntry apply(UUID journalId, EntryLine line, Instant postedAt) {
            if (line.amount().currency() != currency) {
                throw new LedgerException("Account %s is in %s, not %s"
                        .formatted(id, currency, line.amount().currency()));
            }
            BigInteger amount = line.amount().amountMinor();
            balance = line.side() == type.normalSide() ? balance.add(amount) : balance.subtract(amount);

            LedgerEntry entry = LedgerEntry.after(lastSeq, lastHash, journalId, line, postedAt);
            lastSeq = entry.accountSeq();
            lastHash = entry.hash();
            return entry;
        }

        void requireSufficientFunds() {
            if (!allowNegative && balance.signum() < 0) {
                throw new InsufficientFundsException(id);
            }
        }
    }
}
