package com.omnipay.ledger;

import java.util.Optional;

/** Tamper evidence: sealing batches of entries and rechecking the whole ledger. */
public interface LedgerAudit {

    /** Seals every entry posted since the last checkpoint. Empty if there is nothing new. */
    Optional<Checkpoint> checkpoint();

    /** Recomputes chains, balances, journals and checkpoints from scratch. Changes nothing. */
    VerificationReport verify();
}
