package com.omnipay.ledger.internal;

import com.omnipay.ledger.Hold;
import com.omnipay.ledger.HoldConflictException;
import com.omnipay.ledger.HoldNotActiveException;
import com.omnipay.ledger.HoldStatus;
import com.omnipay.ledger.Holds;
import com.omnipay.ledger.InsufficientFundsException;
import com.omnipay.ledger.JournalDraft;
import com.omnipay.ledger.LedgerEntry;
import com.omnipay.ledger.LedgerException;
import com.omnipay.ledger.UnknownAccountException;
import com.omnipay.ledger.UnknownHoldException;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Postgres-backed holds. Lock order is always the hold row first, then account balance rows, so
 * capture, release and expiry of one hold queue up behind each other and cannot deadlock.
 */
@Service
class JdbcHolds implements Holds {

    private final JdbcTemplate jdbc;
    private final JdbcLedger ledger;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    JdbcHolds(JdbcTemplate jdbc, JdbcLedger ledger, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public Hold place(UUID holdId, UUID accountId, Money amount, Duration timeToLive) {
        if (!amount.isPositive() || timeToLive.isNegative() || timeToLive.isZero()) {
            throw new IllegalArgumentException("A hold needs a positive amount and time to live");
        }
        return transaction.execute(status -> {
            requireAccountCurrency(accountId, amount.currency());
            OffsetDateTime expiresAt = now().plus(timeToLive);

            int inserted = jdbc.update("insert into ledger.holds (id, account_id, amount_minor, currency, status,"
                            + " expires_at) values (?,?,?,?,'ACTIVE',?) on conflict (id) do nothing",
                    holdId, accountId, new BigDecimal(amount.amountMinor()), amount.currency().name(), expiresAt);
            if (inserted == 0) {
                Hold existing = find(holdId);
                if (!existing.accountId().equals(accountId) || !existing.amount().equals(amount)) {
                    throw new HoldConflictException(holdId);
                }
                return existing;
            }

            // One statement both checks and reserves; the updated row stays locked until commit.
            int reserved = jdbc.update("update ledger.account_balances set held_minor = held_minor + ?"
                            + " where account_id = ? and (allow_negative or balance_minor - held_minor >= ?)",
                    new BigDecimal(amount.amountMinor()), accountId, new BigDecimal(amount.amountMinor()));
            if (reserved == 0) {
                throw new InsufficientFundsException(accountId); // rolls the hold row back too
            }
            return find(holdId);
        });
    }

    @Override
    public List<LedgerEntry> capture(UUID holdId, JournalDraft journal) {
        return transaction.execute(status -> {
            Hold hold = lock(holdId);
            if (hold.status() == HoldStatus.CAPTURED && hold.captureJournalId().equals(journal.journalId())) {
                return ledger.post(journal); // a retry: returns what was recorded, moves nothing
            }
            if (hold.status() != HoldStatus.ACTIVE) {
                throw new HoldNotActiveException(holdId, hold.status());
            }
            if (!now().toInstant().isBefore(hold.expiresAt())) {
                throw new HoldNotActiveException(holdId, HoldStatus.EXPIRED);
            }

            List<LedgerEntry> entries =
                    ledger.post(journal, new JdbcLedger.Reservation(hold.accountId(), hold.amount()));
            jdbc.update("update ledger.holds set status = 'CAPTURED', closed_at = ?, capture_journal_id = ?"
                    + " where id = ?", now(), journal.journalId(), holdId);
            return entries;
        });
    }

    @Override
    public Hold release(UUID holdId) {
        return transaction.execute(status -> {
            Hold hold = lock(holdId);
            if (hold.status() == HoldStatus.CAPTURED) {
                throw new HoldNotActiveException(holdId, hold.status());
            }
            if (hold.status() == HoldStatus.ACTIVE) {
                close(hold, HoldStatus.RELEASED);
            }
            return find(holdId);
        });
    }

    @Override
    public int expireOverdue() {
        List<UUID> due = jdbc.query(
                "select id from ledger.holds where status = 'ACTIVE' and expires_at <= ? order by expires_at limit 500",
                (rs, row) -> rs.getObject("id", UUID.class), now());

        int expired = 0;
        for (UUID id : due) {
            // One short transaction each, so one problem hold does not block the rest.
            boolean closed = transaction.execute(status -> {
                Hold hold = lock(id);
                if (hold.status() != HoldStatus.ACTIVE) {
                    return false; // captured or released since we looked
                }
                close(hold, HoldStatus.EXPIRED);
                return true;
            });
            expired += closed ? 1 : 0;
        }
        return expired;
    }

    @Override
    public Hold find(UUID holdId) {
        return query("select * from ledger.holds where id = ?", holdId);
    }

    @Override
    public Money available(UUID accountId) {
        List<Money> found = jdbc.query(
                "select b.balance_minor - b.held_minor as available, a.currency from ledger.account_balances b"
                        + " join ledger.accounts a on a.id = b.account_id where b.account_id = ?",
                (rs, row) -> new Money(JdbcLedger.minorUnits(rs, "available"),
                        Currency.valueOf(rs.getString("currency"))),
                accountId);
        if (found.isEmpty()) {
            throw new UnknownAccountException(accountId);
        }
        return found.get(0);
    }

    private Hold lock(UUID holdId) {
        return query("select * from ledger.holds where id = ? for update", holdId);
    }

    private Hold query(String sql, UUID holdId) {
        List<Hold> found = jdbc.query(sql, (rs, row) -> toHold(rs), holdId);
        if (found.isEmpty()) {
            throw new UnknownHoldException(holdId);
        }
        return found.get(0);
    }

    private void close(Hold hold, HoldStatus outcome) {
        BigInteger amount = hold.amount().amountMinor();
        jdbc.update("update ledger.holds set status = ?, closed_at = ? where id = ?",
                outcome.name(), now(), hold.id());
        jdbc.update("update ledger.account_balances set held_minor = held_minor - ? where account_id = ?",
                new BigDecimal(amount), hold.accountId());
    }

    private void requireAccountCurrency(UUID accountId, Currency currency) {
        List<String> found = jdbc.query("select currency from ledger.accounts where id = ?",
                (rs, row) -> rs.getString("currency"), accountId);
        if (found.isEmpty()) {
            throw new UnknownAccountException(accountId);
        }
        if (!found.get(0).equals(currency.name())) {
            throw new LedgerException("Account %s is in %s, not %s".formatted(accountId, found.get(0), currency));
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private static Hold toHold(ResultSet rs) throws SQLException {
        return new Hold(
                rs.getObject("id", UUID.class),
                rs.getObject("account_id", UUID.class),
                new Money(JdbcLedger.minorUnits(rs, "amount_minor"), Currency.valueOf(rs.getString("currency"))),
                HoldStatus.valueOf(rs.getString("status")),
                rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                rs.getObject("capture_journal_id", UUID.class));
    }
}
