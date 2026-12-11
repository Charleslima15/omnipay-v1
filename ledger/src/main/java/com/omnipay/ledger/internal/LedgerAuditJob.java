package com.omnipay.ledger.internal;

import com.omnipay.ledger.LedgerAudit;
import com.omnipay.ledger.VerificationReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Seals new entries and rechecks the ledger every few minutes. */
@Component
class LedgerAuditJob {

    private static final Logger log = LoggerFactory.getLogger(LedgerAuditJob.class);

    private final LedgerAudit audit;

    LedgerAuditJob(LedgerAudit audit) {
        this.audit = audit;
    }

    @Scheduled(
            initialDelayString = "${omnipay.ledger.checkpoint.interval:PT5M}",
            fixedDelayString = "${omnipay.ledger.checkpoint.interval:PT5M}")
    void run() {
        audit.checkpoint().ifPresent(c ->
                log.info("Sealed ledger checkpoint {} ({} entries)", c.number(), c.entryCount()));

        VerificationReport report = audit.verify();
        if (report.clean()) {
            log.info("Ledger verified: {} entries, {} checkpoints, no problems",
                    report.entriesChecked(), report.checkpointsChecked());
        } else {
            // Production would page someone here.
            report.problems().forEach(problem -> log.error("LEDGER INTEGRITY: {}", problem));
        }
    }
}
