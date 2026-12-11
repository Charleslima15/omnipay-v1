package com.omnipay.payments;

/** Every state a payment can be in (spec 3.1). */
public enum PaymentStatus {
    CREATED,
    REQUIRES_ACTION,
    PROCESSING,
    AUTHORIZED,
    CAPTURED,
    SETTLED,
    FAILED,
    EXPIRED,
    CANCELED,
    /** The provider's answer is not known yet. Never assumed to be a failure. */
    UNKNOWN,
    REFUND_PENDING,
    PARTIALLY_REFUNDED,
    REFUNDED,
    DISPUTED,
    DISPUTE_WON,
    DISPUTE_LOST,
    MANUAL_REVIEW
}
