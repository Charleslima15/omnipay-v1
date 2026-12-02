package com.omnipay.shared.money;

/**
 * Supported currencies. {@code scale} is the number of minor-unit decimals
 * (spec 2.1: XAF 0, USD 2, USDC 6, ETH 18).
 */
public enum Currency {
    // Fiat: corridor currencies
    NGN(2, Kind.FIAT),
    KES(2, Kind.FIAT),
    ZAR(2, Kind.FIAT),
    GHS(2, Kind.FIAT),
    TZS(2, Kind.FIAT),
    XAF(0, Kind.FIAT),
    USD(2, Kind.FIAT),
    // Stablecoin / crypto
    USDC(6, Kind.STABLECOIN),
    ETH(18, Kind.CRYPTO);

    public enum Kind { FIAT, STABLECOIN, CRYPTO }

    private final int scale;
    private final Kind kind;

    Currency(int scale, Kind kind) {
        this.scale = scale;
        this.kind = kind;
    }

    public int scale() {
        return scale;
    }

    public Kind kind() {
        return kind;
    }
}
