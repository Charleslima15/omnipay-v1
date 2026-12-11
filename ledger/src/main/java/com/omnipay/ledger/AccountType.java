package com.omnipay.ledger;

/** The five classic accounting categories (spec 2.1). */
public enum AccountType {
    ASSET,
    LIABILITY,
    REVENUE,
    EXPENSE,
    EQUITY;

    /**
     * The side that makes this kind of account grow. Assets and expenses grow with debits; liabilities,
     * revenue and equity grow with credits.
     */
    public Side normalSide() {
        return this == ASSET || this == EXPENSE ? Side.DEBIT : Side.CREDIT;
    }
}
