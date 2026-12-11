package com.omnipay.payments;

import java.time.Duration;

/** Chases payments that have not reached an answer. */
public interface PaymentReconciliation {

    /** @return how many payments changed status */
    int reconcileStale(Duration olderThan);
}
