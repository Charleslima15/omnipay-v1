package com.omnipay.ledger;

import com.omnipay.shared.money.Currency;
import java.util.Objects;
import java.util.UUID;

/**
 * A ledger account: typed, bound to exactly one currency, and explicit about whether it may go
 * negative. Owners are referenced elsewhere by pseudonymous ID only (spec 2.1 and 10).
 */
public record LedgerAccount(
        UUID id, AccountType type, AccountPurpose purpose, Currency currency, boolean allowNegative) {

    public LedgerAccount {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(purpose, "purpose");
        Objects.requireNonNull(currency, "currency");
    }

    /** A new account that may not go negative, which is the safe default. */
    public static LedgerAccount create(AccountType type, AccountPurpose purpose, Currency currency) {
        return new LedgerAccount(UUID.randomUUID(), type, purpose, currency, false);
    }
}
