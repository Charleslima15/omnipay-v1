package com.omnipay.ledger;

import java.util.UUID;

/** A request named an account that does not exist. */
public class UnknownAccountException extends LedgerException {

    public UnknownAccountException(UUID accountId) {
        super("Unknown account " + accountId);
    }
}
