package com.omnipay.payments.internal;

import com.omnipay.payments.PaymentReconciliation;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Chases payments left without an answer for more than a minute. */
@Component
class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final PaymentReconciliation reconciliation;

    ReconciliationJob(PaymentReconciliation reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(
            initialDelayString = "${omnipay.payments.reconcile-interval:PT30S}",
            fixedDelayString = "${omnipay.payments.reconcile-interval:PT30S}")
    void run() {
        int changed = reconciliation.reconcileStale(Duration.ofMinutes(1));
        if (changed > 0) {
            log.info("Reconciliation settled {} payment(s)", changed);
        }
    }
}
