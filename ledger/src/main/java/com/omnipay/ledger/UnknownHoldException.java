package com.omnipay.ledger;

import java.util.UUID;

/** No hold has this id. */
public class UnknownHoldException extends LedgerException {

    public UnknownHoldException(UUID holdId) {
        super("Unknown hold " + holdId);
    }
}
