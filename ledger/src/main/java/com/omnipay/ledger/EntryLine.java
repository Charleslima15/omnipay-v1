package com.omnipay.ledger;

import com.omnipay.shared.money.Money;
import java.util.Objects;
import java.util.UUID;

/**
 * One requested debit or credit. The amount is always positive; the {@link Side} carries the
 * direction.
 */
public record EntryLine(UUID accountId, Side side, Money amount) {

    public EntryLine {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("Entry amount must be positive but was " + amount);
        }
    }

    public static EntryLine debit(UUID accountId, Money amount) {
        return new EntryLine(accountId, Side.DEBIT, amount);
    }

    public static EntryLine credit(UUID accountId, Money amount) {
        return new EntryLine(accountId, Side.CREDIT, amount);
    }
}
