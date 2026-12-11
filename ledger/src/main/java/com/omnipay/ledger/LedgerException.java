package com.omnipay.ledger;

/** Base type for requests the ledger refuses. Nothing is written when one is thrown. */
public class LedgerException extends RuntimeException {

    public LedgerException(String message) {
        super(message);
    }

    public LedgerException(String message, Throwable cause) {
        super(message, cause);
    }
}
