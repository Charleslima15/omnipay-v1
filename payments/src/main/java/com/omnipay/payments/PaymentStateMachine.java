package com.omnipay.payments;

import static com.omnipay.payments.PaymentStatus.*;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** The one place that says which status changes are allowed (spec 3.1). */
public final class PaymentStateMachine {

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = new EnumMap<>(PaymentStatus.class);

    static {
        allow(CREATED, PROCESSING, REQUIRES_ACTION, FAILED, CANCELED, EXPIRED);
        allow(REQUIRES_ACTION, PROCESSING, AUTHORIZED, UNKNOWN, FAILED, CANCELED, EXPIRED);
        allow(PROCESSING, REQUIRES_ACTION, AUTHORIZED, UNKNOWN, FAILED);
        allow(UNKNOWN, REQUIRES_ACTION, AUTHORIZED, FAILED, MANUAL_REVIEW);
        allow(MANUAL_REVIEW, AUTHORIZED, FAILED);
        allow(AUTHORIZED, CAPTURED, CANCELED, EXPIRED);
        allow(CAPTURED, SETTLED, REFUND_PENDING, DISPUTED);
        allow(SETTLED, REFUND_PENDING, DISPUTED);
        allow(REFUND_PENDING, PARTIALLY_REFUNDED, REFUNDED, MANUAL_REVIEW);
        allow(PARTIALLY_REFUNDED, REFUND_PENDING, DISPUTED);
        allow(DISPUTED, DISPUTE_WON, DISPUTE_LOST);
    }

    private PaymentStateMachine() {}

    public static boolean canMove(PaymentStatus from, PaymentStatus to) {
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    /** No further change is possible. */
    public static boolean isFinal(PaymentStatus status) {
        return !ALLOWED.containsKey(status);
    }

    private static void allow(PaymentStatus from, PaymentStatus first, PaymentStatus... rest) {
        ALLOWED.put(from, EnumSet.of(first, rest));
    }
}
