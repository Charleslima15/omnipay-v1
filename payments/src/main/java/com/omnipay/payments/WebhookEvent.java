package com.omnipay.payments;

import java.util.UUID;

/**
 * A verified message from a provider: "something happened to this payment". It deliberately carries no
 * status, because the status is always confirmed with the provider before anything changes.
 */
public record WebhookEvent(String eventId, UUID paymentId) {
}
