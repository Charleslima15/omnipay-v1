package com.omnipay.ledger;

import java.util.UUID;

/** Posting would take an account below zero that may not go negative. */
public class InsufficientFundsException extends LedgerException {

    public InsufficientFundsException(UUID accountId) {
        super("Insufficient funds on account " + accountId);
    }
}
