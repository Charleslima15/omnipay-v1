package com.omnipay.shared.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void parsesIntoMinorUnitsUsingTheCurrencyScale() {
        assertThat(Money.parse("12.34", Currency.USD).amountMinor()).isEqualTo(BigInteger.valueOf(1234));
        assertThat(Money.parse("5000", Currency.XAF).amountMinor()).isEqualTo(BigInteger.valueOf(5000));
        assertThat(Money.parse("1.000001", Currency.USDC).amountMinor()).isEqualTo(BigInteger.valueOf(1_000_001));
    }

    @Test
    void rejectsMoreDecimalsThanTheCurrencyAllows() {
        assertThatThrownBy(() -> Money.parse("1.5", Currency.XAF))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.parse("1.234", Currency.USD))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void handlesEighteenDecimalCryptoWithoutLosingPrecision() {
        Money wei = Money.parse("0.000000000000000001", Currency.ETH);
        assertThat(wei.amountMinor()).isEqualTo(BigInteger.ONE);
        assertThat(wei.toDecimalString()).isEqualTo("0.000000000000000001");
    }

    @Test
    void addAndSubtractAreExact() {
        Money a = Money.ofMinor(10, Currency.USD);
        Money b = Money.ofMinor(20, Currency.USD);
        assertThat(a.add(b)).isEqualTo(Money.ofMinor(30, Currency.USD));
        assertThat(a.subtract(b)).isEqualTo(Money.ofMinor(-10, Currency.USD));
    }

    @Test
    void refusesToMixCurrencies() {
        assertThatThrownBy(() -> Money.ofMinor(1, Currency.USD).add(Money.ofMinor(1, Currency.NGN)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Currency mismatch");
    }

    @Test
    void multiplyRoundsHalfEvenOnce() {
        // 2.5 minor units -> 2 (even), 3.5 -> 4 (even)
        assertThat(Money.ofMinor(5, Currency.USD).multiply(new BigDecimal("0.5")).amountMinor())
                .isEqualTo(BigInteger.valueOf(2));
        assertThat(Money.ofMinor(7, Currency.USD).multiply(new BigDecimal("0.5")).amountMinor())
                .isEqualTo(BigInteger.valueOf(4));
    }

    @Test
    void feeAndResidualAlwaysSumBackToTheOriginal() {
        Money gross = Money.parse("100.01", Currency.USD);
        Money fee = gross.multiply(new BigDecimal("0.015"));
        Money net = gross.subtract(fee);
        assertThat(fee.add(net)).isEqualTo(gross);
    }
}
