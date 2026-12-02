package com.omnipay.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JournalDraftTest {

    private final UUID customer = UUID.randomUUID();
    private final UUID merchant = UUID.randomUUID();
    private final UUID fees = UUID.randomUUID();

    @Test
    void acceptsABalancedJournal() {
        JournalDraft journal = JournalDraft.of(List.of(
                EntryLine.debit(customer, Money.parse("100.00", Currency.USD)),
                EntryLine.credit(merchant, Money.parse("98.50", Currency.USD)),
                EntryLine.credit(fees, Money.parse("1.50", Currency.USD))));

        assertThat(journal.lines()).hasSize(3);
        assertThat(journal.reversalOf()).isNull();
    }

    @Test
    void rejectsAnUnbalancedJournal() {
        assertThatThrownBy(() -> JournalDraft.of(List.of(
                EntryLine.debit(customer, Money.parse("100.00", Currency.USD)),
                EntryLine.credit(merchant, Money.parse("99.99", Currency.USD)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not balanced in USD");
    }

    @Test
    void rejectsASingleLine() {
        assertThatThrownBy(() -> JournalDraft.of(List.of(
                EntryLine.debit(customer, Money.parse("1.00", Currency.USD)))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsZeroAndNegativeAmounts() {
        assertThatThrownBy(() -> EntryLine.debit(customer, Money.zero(Currency.USD)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EntryLine.credit(customer, Money.ofMinor(-5, Currency.USD)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void eachCurrencyMustBalanceOnItsOwn() {
        // A cross-currency transfer posts through FX accounts so every currency balances (spec 2.2).
        UUID fxUsd = UUID.randomUUID();
        UUID fxNgn = UUID.randomUUID();
        UUID payer = UUID.randomUUID();
        UUID payee = UUID.randomUUID();

        JournalDraft fx = JournalDraft.of(List.of(
                EntryLine.debit(payer, Money.parse("10.00", Currency.USD)),
                EntryLine.credit(fxUsd, Money.parse("10.00", Currency.USD)),
                EntryLine.debit(fxNgn, Money.parse("15000.00", Currency.NGN)),
                EntryLine.credit(payee, Money.parse("15000.00", Currency.NGN))));

        assertThat(fx.lines()).hasSize(4);

        // Debits and credits match in total number, but not per currency: must be refused.
        assertThatThrownBy(() -> JournalDraft.of(List.of(
                EntryLine.debit(payer, Money.parse("10.00", Currency.USD)),
                EntryLine.credit(payee, Money.parse("15000.00", Currency.NGN)))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reversalFlipsEverySideAndPointsBackAtTheOriginal() {
        JournalDraft original = JournalDraft.of(List.of(
                EntryLine.debit(customer, Money.parse("5.00", Currency.USD)),
                EntryLine.credit(merchant, Money.parse("5.00", Currency.USD))));

        JournalDraft reversal = original.reverse();

        assertThat(reversal.reversalOf()).isEqualTo(original.journalId());
        assertThat(reversal.journalId()).isNotEqualTo(original.journalId());
        assertThat(reversal.lines().get(0).side()).isEqualTo(Side.CREDIT);
        assertThat(reversal.lines().get(1).side()).isEqualTo(Side.DEBIT);
    }

    @Test
    void linesAreDefensivelyCopied() {
        var mutable = new java.util.ArrayList<>(List.of(
                EntryLine.debit(customer, Money.parse("1.00", Currency.USD)),
                EntryLine.credit(merchant, Money.parse("1.00", Currency.USD))));
        JournalDraft journal = JournalDraft.of(mutable);

        mutable.clear();

        assertThat(journal.lines()).hasSize(2);
    }
}
