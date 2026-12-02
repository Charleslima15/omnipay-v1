package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.omnipay.ledger.AccountPurpose;
import com.omnipay.ledger.AccountType;
import com.omnipay.ledger.EntryLine;
import com.omnipay.ledger.LedgerAccount;
import com.omnipay.ledger.LedgerEntry;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Proves the DATABASE enforces the ledger invariants, whatever the application does.
 * Runs against a real Postgres via Testcontainers; skipped automatically when Docker is off.
 */
@Testcontainers(disabledWithoutDocker = true)
class LedgerInvariantsIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    private Connection conn;
    private LedgerAccount alice;
    private LedgerAccount bob;

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    @BeforeEach
    void openTransactionWithTwoUsdAccounts() throws Exception {
        conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        conn.setAutoCommit(false);
        alice = LedgerAccount.create(AccountType.LIABILITY, AccountPurpose.WALLET, Currency.USD);
        bob = LedgerAccount.create(AccountType.LIABILITY, AccountPurpose.WALLET, Currency.USD);
        insertAccount(alice);
        insertAccount(bob);
        conn.commit();
    }

    @AfterEach
    void closeConnection() throws Exception {
        conn.rollback();
        conn.close();
    }

    @Test
    void aBalancedJournalCommits() throws Exception {
        UUID journal = insertJournal();
        LedgerEntry a = entry(null, journal, EntryLine.debit(alice.id(), usd("10.00")));
        LedgerEntry b = entry(null, journal, EntryLine.credit(bob.id(), usd("10.00")));
        insertEntry(a);
        insertEntry(b);
        conn.commit();

        assertThat(count("select count(*) from ledger.entries where journal_id = ?", journal)).isEqualTo(2);
    }

    @Test
    void anUnbalancedJournalIsRejectedAtCommit() throws Exception {
        UUID journal = insertJournal();
        insertEntry(entry(null, journal, EntryLine.debit(alice.id(), usd("10.00"))));
        insertEntry(entry(null, journal, EntryLine.credit(bob.id(), usd("9.99"))));

        assertThatThrownBy(conn::commit)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("not balanced");
    }

    @Test
    void postedEntriesCannotBeUpdatedOrDeleted() throws Exception {
        UUID journal = postBalancedJournal();

        assertThatThrownBy(() -> execute("update ledger.entries set amount_minor = 1 where journal_id = ?", journal))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("append-only");
        conn.rollback();

        assertThatThrownBy(() -> execute("delete from ledger.entries where journal_id = ?", journal))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void aSequenceGapIsRejected() throws Exception {
        UUID first = insertJournal();
        LedgerEntry a1 = entry(null, first, EntryLine.debit(alice.id(), usd("5.00")));
        insertEntry(a1);
        insertEntry(entry(null, first, EntryLine.credit(bob.id(), usd("5.00"))));
        conn.commit();

        // Build a valid second entry for alice, then forge its sequence number to skip one.
        UUID second = insertJournal();
        LedgerEntry good = entry(a1, second, EntryLine.debit(alice.id(), usd("1.00")));
        LedgerEntry gap = new LedgerEntry(good.journalId(), good.accountId(), good.accountSeq() + 1,
                good.side(), good.amount(), good.postedAt(), good.prevHash(), good.hash());

        assertThatThrownBy(() -> insertEntry(gap))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("breaks the hash chain");
    }

    @Test
    void aWrongPreviousHashIsRejected() throws Exception {
        UUID first = insertJournal();
        LedgerEntry a1 = entry(null, first, EntryLine.debit(alice.id(), usd("5.00")));
        insertEntry(a1);
        insertEntry(entry(null, first, EntryLine.credit(bob.id(), usd("5.00"))));
        conn.commit();

        UUID second = insertJournal();
        // Entry built as if it were the first one: carries the genesis prev_hash but seq 1 again.
        LedgerEntry forged = entry(null, second, EntryLine.debit(alice.id(), usd("1.00")));

        assertThatThrownBy(() -> insertEntry(forged))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void anEntryInTheWrongCurrencyIsRejected() throws Exception {
        UUID journal = insertJournal();
        // alice is a USD account; an NGN entry must not be accepted on it.
        LedgerEntry wrong = entry(null, journal, EntryLine.debit(alice.id(), Money.parse("10.00", Currency.NGN)));

        assertThatThrownBy(() -> insertEntry(wrong))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("foreign key");
    }

    // ----- helpers -----

    private UUID postBalancedJournal() throws Exception {
        UUID journal = insertJournal();
        insertEntry(entry(null, journal, EntryLine.debit(alice.id(), usd("3.00"))));
        insertEntry(entry(null, journal, EntryLine.credit(bob.id(), usd("3.00"))));
        conn.commit();
        return journal;
    }

    private static Money usd(String amount) {
        return Money.parse(amount, Currency.USD);
    }

    private static LedgerEntry entry(LedgerEntry previous, UUID journal, EntryLine line) {
        return LedgerEntry.next(previous, journal, line, NOW);
    }

    private void insertAccount(LedgerAccount a) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "insert into ledger.accounts (id, account_type, purpose, currency, allow_negative) values (?,?,?,?,?)")) {
            ps.setObject(1, a.id());
            ps.setString(2, a.type().name());
            ps.setString(3, a.purpose().name());
            ps.setString(4, a.currency().name());
            ps.setBoolean(5, a.allowNegative());
            ps.executeUpdate();
        }
    }

    private UUID insertJournal() throws SQLException {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = conn.prepareStatement("insert into ledger.journals (id) values (?)")) {
            ps.setObject(1, id);
            ps.executeUpdate();
        }
        return id;
    }

    private void insertEntry(LedgerEntry e) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "insert into ledger.entries (journal_id, account_id, account_seq, side, amount_minor, currency,"
                        + " posted_at, prev_hash, entry_hash) values (?,?,?,?,?,?,?,?,?)")) {
            ps.setObject(1, e.journalId());
            ps.setObject(2, e.accountId());
            ps.setLong(3, e.accountSeq());
            ps.setString(4, e.side().name());
            ps.setBigDecimal(5, new java.math.BigDecimal(e.amount().amountMinor()));
            ps.setString(6, e.amount().currency().name());
            ps.setObject(7, OffsetDateTime.ofInstant(e.postedAt(), ZoneOffset.UTC));
            ps.setBytes(8, e.prevHash().bytes());
            ps.setBytes(9, e.hash().bytes());
            ps.executeUpdate();
        }
    }

    private void execute(String sql, UUID param) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, param);
            ps.executeUpdate();
        }
    }

    private long count(String sql, UUID param) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
