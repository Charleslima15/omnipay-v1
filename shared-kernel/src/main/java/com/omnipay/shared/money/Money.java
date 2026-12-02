package com.omnipay.shared.money;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * An amount in the minor units of one currency (spec 2.3). Never uses float or double.
 *
 * <p>Rounding happens only where explicitly requested ({@link #multiply}, {@link #ofRounded}),
 * always with HALF_EVEN, so callers can post any residual to a rounding account.
 */
public record Money(BigInteger amountMinor, Currency currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(amountMinor, "amountMinor");
        Objects.requireNonNull(currency, "currency");
    }

    public static Money ofMinor(long amountMinor, Currency currency) {
        return new Money(BigInteger.valueOf(amountMinor), currency);
    }

    public static Money zero(Currency currency) {
        return new Money(BigInteger.ZERO, currency);
    }

    /** Parses a decimal string exactly; rejects more decimals than the currency allows. */
    public static Money parse(String decimal, Currency currency) {
        Objects.requireNonNull(decimal, "decimal");
        BigDecimal value = new BigDecimal(decimal);
        try {
            return new Money(value.setScale(currency.scale(), RoundingMode.UNNECESSARY)
                    .movePointRight(currency.scale()).toBigIntegerExact(), currency);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(
                    "%s has more than %d decimal places for %s"
                            .formatted(decimal, currency.scale(), currency), e);
        }
    }

    /** Rounds a major-unit decimal to minor units using HALF_EVEN. Use only at defined boundaries. */
    public static Money ofRounded(BigDecimal majorAmount, Currency currency) {
        Objects.requireNonNull(majorAmount, "majorAmount");
        return new Money(majorAmount.setScale(currency.scale(), RoundingMode.HALF_EVEN)
                .movePointRight(currency.scale()).toBigIntegerExact(), currency);
    }

    public Money add(Money other) {
        requireSameCurrency(other);
        return new Money(amountMinor.add(other.amountMinor), currency);
    }

    public Money subtract(Money other) {
        requireSameCurrency(other);
        return new Money(amountMinor.subtract(other.amountMinor), currency);
    }

    public Money negate() {
        return new Money(amountMinor.negate(), currency);
    }

    /** Multiplies by a rate (for example a 1.5% fee is 0.015), rounding once, HALF_EVEN. */
    public Money multiply(BigDecimal rate) {
        Objects.requireNonNull(rate, "rate");
        BigDecimal result = new BigDecimal(amountMinor).multiply(rate)
                .setScale(0, RoundingMode.HALF_EVEN);
        return new Money(result.toBigIntegerExact(), currency);
    }

    public boolean isZero() {
        return amountMinor.signum() == 0;
    }

    public boolean isPositive() {
        return amountMinor.signum() > 0;
    }

    public boolean isNegative() {
        return amountMinor.signum() < 0;
    }

    /** Decimal string in major units, for display and provider payloads. */
    public String toDecimalString() {
        return new BigDecimal(amountMinor, currency.scale()).toPlainString();
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return amountMinor.compareTo(other.amountMinor);
    }

    @Override
    public String toString() {
        return toDecimalString() + " " + currency;
    }

    private void requireSameCurrency(Money other) {
        if (currency != other.currency) {
            throw new IllegalArgumentException(
                    "Currency mismatch: " + currency + " vs " + other.currency);
        }
    }
}
