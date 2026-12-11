package com.omnipay.ledger;

import java.util.UUID;

/** A hold id was reused for a different request. */
public class HoldConflictException extends LedgerException {

    public HoldConflictException(UUID holdId) {
        super("Hold " + holdId + " already exists with different content");
    }
}
