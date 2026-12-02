package com.omnipay.ledger;

import java.util.Arrays;
import java.util.HexFormat;

/** An immutable 32-byte SHA-256 value. Wraps a byte array so it has real equals and hashCode. */
public final class Hash {

    public static final int LENGTH = 32;

    /** The "previous hash" of the first entry on an account. */
    public static final Hash GENESIS = new Hash(new byte[LENGTH]);

    private final byte[] bytes;

    private Hash(byte[] bytes) {
        this.bytes = bytes;
    }

    public static Hash of(byte[] bytes) {
        if (bytes.length != LENGTH) {
            throw new IllegalArgumentException("A hash is " + LENGTH + " bytes but got " + bytes.length);
        }
        return new Hash(bytes.clone());
    }

    /** A copy, so callers cannot change this hash. */
    public byte[] bytes() {
        return bytes.clone();
    }

    public String toHex() {
        return HexFormat.of().formatHex(bytes);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Hash other && Arrays.equals(bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return toHex();
    }
}
