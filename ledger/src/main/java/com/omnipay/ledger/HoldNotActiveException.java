package com.omnipay.ledger;

import java.util.UUID;

/** The hold has already ended. */
public class HoldNotActiveException extends LedgerException {

    public HoldNotActiveException(UUID holdId, HoldStatus status) {
        super("Hold " + holdId + " is no longer active: " + status);
    }
}
