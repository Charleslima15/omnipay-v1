package com.omnipay.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;

/**
 * Property-based tests (spec 11.4): instead of hand-picked examples, jqwik generates hundreds of
 * random inputs per property and tries to find one that breaks the rule.
 */
class LedgerPropertiesTest {

    @Property(tries = 300)
    void anyJournalBuiltToBalanceIsAccepted(
            @ForAll @Size(min = 1, max = 20) List<@LongRange(min = 1, max = 1_000_000_000L) Long> debits,
            @ForAll Currency currency) {

        JournalDraft journal = JournalDraft.of(balancedLines(debits, currency, 0));

        BigInteger debitTotal = BigInteger.ZERO;
        BigInteger creditTotal = BigInteger.ZERO;
        for (EntryLine line : journal.lines()) {
            if (line.side() == Side.DEBIT) {
                debitTotal = debitTotal.add(line.amount().amountMinor());
            } else {
                creditTotal = creditTotal.add(line.amount().amountMinor());
            }
        }
        assertThat(debitTotal).isEqualTo(creditTotal);
    }

    @Property(tries = 300)
    void anyJournalOffByEvenOneMinorUnitIsRejected(
            @ForAll @Size(min = 1, max = 20) List<@LongRange(min = 1, max = 1_000_000_000L) Long> debits,
            @ForAll Currency currency) {

        assertThatThrownBy(() -> JournalDraft.of(balancedLines(debits, currency, 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Property(tries = 300)
    void reversingAJournalTwiceRestoresTheOriginalSides(
            @ForAll @Size(min = 1, max = 10) List<@LongRange(min = 1, max = 1_000_000L) Long> debits,
            @ForAll Currency currency) {

        JournalDraft original = JournalDraft.of(balancedLines(debits, currency, 0));
        JournalDraft twice = original.reverse().reverse();

        assertThat(twice.lines()).isEqualTo(original.lines());
    }

    @Property(tries = 200)
    void aChainOfAnyLengthVerifies(
            @ForAll @Size(min = 1, max = 60) List<@LongRange(min = 1, max = 1_000_000_000L) Long> amounts,
            @ForAll Currency currency) {

        assertThat(ChainVerifier.verify(buildChain(amounts, currency)).valid()).isTrue();
    }

    @Property(tries = 300)
    void tamperingWithAnySingleEntryIsDetectedAtThatEntry(
            @ForAll @Size(min = 1, max = 60) List<@LongRange(min = 1, max = 1_000_000_000L) Long> amounts,
            @ForAll @IntRange(min = 0, max = 1000) int rawIndex,
            @ForAll Currency currency) {

        List<LedgerEntry> entries = buildChain(amounts, currency);
        int index = rawIndex % entries.size();
        LedgerEntry victim = entries.get(index);

        Money tampered = new Money(victim.amount().amountMinor().add(BigInteger.ONE), currency);
        entries.set(index, new LedgerEntry(victim.journalId(), victim.accountId(), victim.accountSeq(),
                victim.side(), tampered, victim.postedAt(), victim.prevHash(), victim.hash()));

        ChainVerifier.Result result = ChainVerifier.verify(entries);

        assertThat(result.valid()).isFalse();
        assertThat(result.failedAtSeq()).isEqualTo(victim.accountSeq());
    }

    @Property(tries = 300)
    void deletingAnyEntryExceptTheLastIsDetected(
            @ForAll @Size(min = 2, max = 60) List<@LongRange(min = 1, max = 1_000_000L) Long> amounts,
            @ForAll @IntRange(min = 0, max = 1000) int rawIndex,
            @ForAll Currency currency) {

        List<LedgerEntry> entries = buildChain(amounts, currency);
        // Removing the LAST entry leaves a shorter but still valid chain: truncation at the tail
        // is caught by checkpoints (a signed record of how far the chain had grown), not by the chain.
        int index = rawIndex % (entries.size() - 1);
        entries.remove(index);

        assertThat(ChainVerifier.verify(entries).valid()).isFalse();
    }

    // ----- helpers -----

    /** Debit lines for each amount, and one credit line for their total plus {@code skew}. */
    private static List<EntryLine> balancedLines(List<Long> debits, Currency currency, long skew) {
        List<EntryLine> lines = new ArrayList<>();
        long total = 0;
        for (long amount : debits) {
            lines.add(EntryLine.debit(UUID.randomUUID(), Money.ofMinor(amount, currency)));
            total += amount;
        }
        lines.add(EntryLine.credit(UUID.randomUUID(), Money.ofMinor(total + skew, currency)));
        return lines;
    }

    private static List<LedgerEntry> buildChain(List<Long> amounts, Currency currency) {
        UUID account = UUID.randomUUID();
        java.time.Instant now = java.time.Instant.parse("2026-12-02T09:00:00Z");
        List<LedgerEntry> entries = new ArrayList<>();
        LedgerEntry previous = null;
        int i = 0;
        for (long amount : amounts) {
            EntryLine line = new EntryLine(account, i % 2 == 0 ? Side.DEBIT : Side.CREDIT,
                    Money.ofMinor(amount, currency));
            previous = LedgerEntry.next(previous, UUID.randomUUID(), line, now.plusSeconds(i++));
            entries.add(previous);
        }
        return entries;
    }
}
