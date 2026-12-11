package com.omnipay.ledger;

/** A hold starts ACTIVE and ends in exactly one of the other three states. */
public enum HoldStatus {
    ACTIVE,
    CAPTURED,
    RELEASED,
    EXPIRED
}
