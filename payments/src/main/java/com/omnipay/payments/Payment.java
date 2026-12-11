package com.omnipay.payments;

import com.omnipay.shared.money.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * A request to collect money for a merchant.
 *
 * @param payerReference the merchant's own pseudonymous id for the payer, not a name or phone number
 * @param version        increases on every change, so two writers cannot overwrite each other
 */
public record Payment(
        UUID id,
        UUID merchantId,
        String payerReference,
        Money amount,
        PaymentStatus status,
        String rail,
        String providerReference,
        long version,
        Instant createdAt) {
}
