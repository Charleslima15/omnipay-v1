package com.omnipay.ledger;

/** What an account is used for (spec 2.1). */
public enum AccountPurpose {
    WALLET,
    ESCROW,
    FEES,
    PROVIDER_CLEARING,
    FX,
    ROUNDING
}
