package com.omnipay.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChainVerifierTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final Instant START = Instant.parse("2026-12-02T09:00:00Z");

    /** Builds a valid chain of {@code n} entries on one account. */
    static List<LedgerEntry> chain(int n) {
        List<LedgerEntry> entries = new ArrayList<>();
        LedgerEntry previous = null;
        for (int i = 1; i <= n; i++) {
            EntryLine line = new EntryLine(ACCOUNT, i % 2 == 0 ? Side.CREDIT : Side.DEBIT,
                    Money.ofMinor(100L * i, Currency.USD));
            previous = LedgerEntry.next(previous, UUID.randomUUID(), line, START.plusSeconds(i));
            entries.add(previous);
        }
        return entries;
    }

    @Test
    void anEmptyChainIsValid() {
        assertThat(ChainVerifier.verify(List.of()).valid()).isTrue();
    }

    @Test
    void aWellFormedChainVerifies() {
        assertThat(ChainVerifier.verify(chain(25)).valid()).isTrue();
    }

    @Test
    void firstEntryStartsAtSequenceOneWithTheGenesisHash() {
        LedgerEntry first = chain(1).get(0);
        assertThat(first.accountSeq()).isEqualTo(1);
        assertThat(first.prevHash()).isEqualTo(Hash.GENESIS);
    }

    @Test
    void detectsAnEditedAmount() {
        List<LedgerEntry> entries = chain(5);
        LedgerEntry original = entries.get(2);
        entries.set(2, new LedgerEntry(original.journalId(), original.accountId(), original.accountSeq(),
                original.side(), Money.ofMinor(1, Currency.USD), original.postedAt(),
                original.prevHash(), original.hash()));

        ChainVerifier.Result result = ChainVerifier.verify(entries);

        assertThat(result.valid()).isFalse();
        assertThat(result.failedAtSeq()).isEqualTo(3);
        assertThat(result.reason()).contains("stored hash");
    }

    @Test
    void detectsADeletedEntry() {
        List<LedgerEntry> entries = chain(5);
        entries.remove(1); // remove seq 2

        ChainVerifier.Result result = ChainVerifier.verify(entries);

        assertThat(result.valid()).isFalse();
        assertThat(result.failedAtSeq()).isEqualTo(3);
        assertThat(result.reason()).contains("expected sequence 2");
    }

    @Test
    void detectsReorderedEntries() {
        List<LedgerEntry> entries = chain(4);
        LedgerEntry swap = entries.get(1);
        entries.set(1, entries.get(2));
        entries.set(2, swap);

        assertThat(ChainVerifier.verify(entries).valid()).isFalse();
    }

    @Test
    void detectsABrokenLinkEvenIfTheEntryHashIsSelfConsistent() {
        List<LedgerEntry> entries = chain(3);
        LedgerEntry e = entries.get(2);
        Hash fakePrev = Hash.GENESIS; // the real previous hash is entry 2's hash, so this is a forgery
        // Re-hash entry 3 against a forged prev hash so its own hash is internally consistent.
        Hash forgedHash = EntryHasher.compute(fakePrev, e.journalId(), e.accountId(), e.accountSeq(),
                e.side(), e.amount(), e.postedAt());
        entries.set(2, new LedgerEntry(e.journalId(), e.accountId(), e.accountSeq(), e.side(), e.amount(),
                e.postedAt(), fakePrev, forgedHash));

        ChainVerifier.Result result = ChainVerifier.verify(entries);

        assertThat(result.valid()).isFalse();
        assertThat(result.failedAtSeq()).isEqualTo(3);
        assertThat(result.reason()).contains("prev_hash");
    }

    @Test
    void detectsAnEntryFromAnotherAccount() {
        List<LedgerEntry> entries = chain(3);
        EntryLine foreign = EntryLine.debit(UUID.randomUUID(), Money.ofMinor(5, Currency.USD));
        LedgerEntry alien = LedgerEntry.next(null, UUID.randomUUID(), foreign, START);
        entries.add(alien);

        assertThat(ChainVerifier.verify(entries).valid()).isFalse();
    }
}
