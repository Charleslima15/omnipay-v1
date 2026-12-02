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
        Objects.requireNonNull(journalId, "journalId");
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(postedAt, "postedAt");

        long seq;
        Hash prevHash;
        if (previous == null) {
            seq = 1;
            prevHash = Hash.GENESIS;
        } else {
            if (!previous.accountId().equals(line.accountId())) {
                throw new IllegalArgumentException("previous entry belongs to a different account");
            }
            seq = previous.accountSeq() + 1;
            prevHash = previous.hash();
        }
        Instant at = postedAt.truncatedTo(ChronoUnit.MICROS);
        Hash hash = EntryHasher.compute(prevHash, journalId, line.accountId(), seq, line.side(), line.amount(), at);
        return new LedgerEntry(journalId, line.accountId(), seq, line.side(), line.amount(), at, prevHash, hash);
    }
}
