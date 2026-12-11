package com.omnipay.payments;

import com.omnipay.shared.money.Money;
import java.util.UUID;

/** What payments needs from a bank, card network or mobile-money operator. */
public interface PaymentProvider {

    String rail();

    /**
     * Asks the provider to collect. The payment id is sent as the provider's idempotency reference.
     * Throwing means the outcome is UNKNOWN, not that the charge failed.
     */
    ProviderResult charge(UUID paymentId, String payerReference, Money amount);

    /** Asks what happened to an earlier charge. */
    ProviderResult status(UUID paymentId, Money amount);
}
