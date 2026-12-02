package com.omnipay.ledger;

import com.omnipay.shared.money.Currency;
import java.math.BigInteger;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The entries of one business event, not yet posted. Construction enforces the first ledger
 * invariant (spec 2.2): for every currency, total debits equal total credits. An unbalanced journal
 * cannot exist as an object.
 *
 * @param reversalOf the journal this one reverses, or null. Corrections are new journals, never edits.
 */
public record JournalDraft(UUID journalId, List<EntryLine> lines, UUID reversalOf) {

    public JournalDraft {
        Objects.requireNonNull(journalId, "journalId");
        Objects.requireNonNull(lines, "lines");
        lines = List.copyOf(lines);
        if (lines.size() < 2) {
            throw new IllegalArgumentException("A journal needs at least two entry lines");
        }
        requireBalancedPerCurrency(lines);
    }

    public static JournalDraft of(List<EntryLine> lines) {
        return new JournalDraft(UUID.randomUUID(), lines, null);
    }

    /** The mirror-image journal that cancels this one. Every side is flipped. */
    public JournalDraft reverse() {
        List<EntryLine> flipped = lines.stream()
                .map(l -> new EntryLine(l.accountId(), l.side().opposite(), l.amount()))
                .toList();
        return new JournalDraft(UUID.randomUUID(), flipped, journalId);
    }

    private static void requireBalancedPerCurrency(List<EntryLine> lines) {
        Map<Currency, BigInteger> net = new EnumMap<>(Currency.class);
        for (EntryLine line : lines) {
            BigInteger signed = line.side() == Side.DEBIT
                    ? line.amount().amountMinor()
                    : line.amount().amountMinor().negate();
            net.merge(line.amount().currency(), signed, BigInteger::add);
        }
        net.forEach((currency, total) -> {
            if (total.signum() != 0) {
                throw new IllegalArgumentException(
                        "Journal is not balanced in %s: debits minus credits = %s".formatted(currency, total));
            }
        });
    }
}
