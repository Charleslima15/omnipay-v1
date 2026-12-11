package com.omnipay.payments;

import com.omnipay.shared.money.Money;
import java.util.UUID;
import java.util.function.Function;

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

    /**
     * Proves a webhook came from this provider and reads it.
     *
     * @param body   the exact bytes received; a signature is over bytes, not over parsed JSON
     * @param header looks up a request header, returning null if absent
     * @throws WebhookRejectedException if it is not authentic or cannot be read
     */
    WebhookEvent readWebhook(byte[] body, Function<String, String> header);
}
