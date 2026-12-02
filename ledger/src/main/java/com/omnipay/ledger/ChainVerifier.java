package com.omnipay.ledger;

import java.util.List;

/**
 * Recomputes an account's hash chain from scratch and reports the first problem (spec 2.2 invariant 4,
 * the verifier). It trusts nothing stored: sequence numbers, links and hashes are all re-checked.
 */
public final class ChainVerifier {

    private ChainVerifier() {}

    public record Result(boolean valid, Long failedAtSeq, String reason) {
        public static Result ok() {
            return new Result(true, null, null);
        }

        public static Result failed(long seq, String reason) {
            return new Result(false, seq, reason);
        }
    }

    /** @param entries every entry of ONE account, in the order they were posted */
    public static Result verify(List<LedgerEntry> entries) {
        Hash expectedPrev = Hash.GENESIS;
        long expectedSeq = 1;
        var accountId = entries.isEmpty() ? null : entries.get(0).accountId();

        for (LedgerEntry e : entries) {
            if (!e.accountId().equals(accountId)) {
                return Result.failed(e.accountSeq(), "entry belongs to a different account");
            }
            if (e.accountSeq() != expectedSeq) {
                return Result.failed(e.accountSeq(),
                        "expected sequence %d (gap, duplicate or reorder)".formatted(expectedSeq));
            }
            if (!e.prevHash().equals(expectedPrev)) {
                return Result.failed(e.accountSeq(), "prev_hash does not match the previous entry");
            }
            Hash recomputed = EntryHasher.compute(
                    e.prevHash(), e.journalId(), e.accountId(), e.accountSeq(), e.side(), e.amount(), e.postedAt());
            if (!recomputed.equals(e.hash())) {
                return Result.failed(e.accountSeq(), "stored hash does not match the entry's contents");
            }
            expectedPrev = e.hash();
            expectedSeq++;
        }
        return Result.ok();
    }
}
