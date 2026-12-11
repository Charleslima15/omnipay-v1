package com.omnipay.ledger.internal;

import com.omnipay.ledger.Holds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Frees money whose hold has run out. */
@Component
class HoldExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(HoldExpiryJob.class);

    private final Holds holds;

    HoldExpiryJob(Holds holds) {
        this.holds = holds;
    }

    @Scheduled(
            initialDelayString = "${omnipay.ledger.holds.expiry-interval:PT1M}",
            fixedDelayString = "${omnipay.ledger.holds.expiry-interval:PT1M}")
    void run() {
        int expired = holds.expireOverdue();
        if (expired > 0) {
            log.info("Expired {} hold(s)", expired);
        }
    }
}
