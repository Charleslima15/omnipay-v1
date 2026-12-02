package com.omnipay.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EntryHasherTest {

    private static final UUID JOURNAL = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Instant AT = Instant.parse("2026-12-02T10:15:30.123456Z");
    private static final Money TEN = Money.parse("10.00", Currency.USD);

    private Hash base() {
        return EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 1, Side.DEBIT, TEN, AT);
    }

    @Test
    void isDeterministic() {
        assertThat(base()).isEqualTo(base());
        assertThat(base().bytes()).hasSize(32);
    }

    @Test
    void changingAnyFieldChangesTheHash() {
        Hash h = base();

        assertThat(EntryHasher.compute(Hash.of(filled((byte) 1)), JOURNAL, ACCOUNT, 1, Side.DEBIT, TEN, AT)).isNotEqualTo(h);
        assertThat(EntryHasher.compute(Hash.GENESIS, UUID.randomUUID(), ACCOUNT, 1, Side.DEBIT, TEN, AT)).isNotEqualTo(h);
        assertThat(EntryHasher.compute(Hash.GENESIS, JOURNAL, UUID.randomUUID(), 1, Side.DEBIT, TEN, AT)).isNotEqualTo(h);
        assertThat(EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 2, Side.DEBIT, TEN, AT)).isNotEqualTo(h);
        assertThat(EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 1, Side.CREDIT, TEN, AT)).isNotEqualTo(h);
        assertThat(EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 1, Side.DEBIT, Money.parse("10.01", Currency.USD), AT)).isNotEqualTo(h);
        assertThat(EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 1, Side.DEBIT, Money.parse("10.00", Currency.NGN), AT)).isNotEqualTo(h);
        assertThat(EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 1, Side.DEBIT, TEN, AT.plusNanos(1_000))).isNotEqualTo(h);
    }

    @Test
    void timeIsHashedAtMicrosecondPrecision() {
        // Sub-microsecond nanos are not stored by Postgres, so they must not affect the hash.
        Instant withExtraNanos = AT.plusNanos(999);
        assertThat(EntryHasher.utcMicros(withExtraNanos)).isEqualTo(EntryHasher.utcMicros(AT));
    }

    @Test
    void lengthPrefixingStopsFieldsFromShiftingIntoEachOther() {
        // 1 minor unit at seq 11 versus 11 minor units at seq 1: same concatenated digits "111",
        // but different field boundaries, so the hashes must differ.
        Hash a = EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 11, Side.DEBIT, Money.ofMinor(1, Currency.XAF), AT);
        Hash b = EntryHasher.compute(Hash.GENESIS, JOURNAL, ACCOUNT, 1, Side.DEBIT, Money.ofMinor(11, Currency.XAF), AT);
        assertThat(a).isNotEqualTo(b);
    }

    private static byte[] filled(byte value) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, value);
        return bytes;
    }
}
