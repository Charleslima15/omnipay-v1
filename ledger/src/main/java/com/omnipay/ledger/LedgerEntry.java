package com.omnipay.ledger;

import com.omnipay.shared.money.Money;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * An immutable posted debit or credit line, linked to the previous entry on the same account by
 * its hash. {@code accountSeq} starts at 1 and has no gaps.
 */
public record LedgerEntry(
        UUID journalId,
        UUID accountId,
        long accountSeq,
        Side side,
        Money amount,
        Instant postedAt,
        Hash prevHash,
        Hash hash) {

    public LedgerEntry {
        Objects.requireNonNull(journalId, "journalId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(postedAt, "postedAt");
        Objects.requireNonNull(prevHash, "prevHash");
        Objects.requireNonNull(hash, "hash");
        if (accountSeq < 1) {
            throw new IllegalArgumentException("accountSeq starts at 1 but was " + accountSeq);
        }
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("Entry amount must be positive but was " + amount);
        }
        // The database keeps microseconds, so we keep microseconds too. Hashes then match exactly.
        postedAt = postedAt.truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * Builds the next entry on an account.
     *
     * @param previous the account's latest entry, or null if this is its first
     */
    public static LedgerEntry next(LedgerEntry previous, UUID journalId, EntryLine line, Instant postedAt) {
        if (previous == null) {
            return after(0, Hash.GENESIS, journalId, line, postedAt);
        }
        if (!previous.accountId().equals(line.accountId())) {
            throw new IllegalArgumentException("previous entry belongs to a different account");
        }
        return after(previous.accountSeq(), previous.hash(), journalId, line, postedAt);
    }

    /**
     * Builds the entry that follows a known chain position.
     *
     * @param lastSeq  the account's latest sequence number, 0 if it has no entries
     * @param lastHash the account's latest hash, {@link Hash#GENESIS} if it has no entries
     */
    public static LedgerEntry after(long lastSeq, Hash lastHash, UUID journalId, EntryLine line, Instant postedAt) {
        Objects.requireNonNull(lastHash, "lastHash");
        Objects.requireNonNull(journalId, "journalId");
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(postedAt, "postedAt");

        long seq = lastSeq + 1;
        Instant at = postedAt.truncatedTo(ChronoUnit.MICROS);
        Hash hash = EntryHasher.compute(lastHash, journalId, line.accountId(), seq, line.side(), line.amount(), at);
        return new LedgerEntry(journalId, line.accountId(), seq, line.side(), line.amount(), at, lastHash, hash);
    }
}
