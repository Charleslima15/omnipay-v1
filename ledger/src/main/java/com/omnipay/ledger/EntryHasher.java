package com.omnipay.ledger;

import com.omnipay.shared.money.Money;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.UUID;

/**
 * Computes the per-account hash chain (spec 2.2 invariant 3):
 *
 * <pre>entry_hash = SHA-256(prev_hash || canonical(journal_id, account_id, account_seq, side,
 *                                              amount_minor, currency, posted_at_utc_micros))</pre>
 *
 * <p>Each field is written as a 4-byte length followed by its UTF-8 bytes, so fields cannot be
 * shifted into each other (for example moving a digit from one field to the next).
 */
public final class EntryHasher {

    private EntryHasher() {}

    public static Hash compute(
            Hash prevHash,
            UUID journalId,
            UUID accountId,
            long accountSeq,
            Side side,
            Money amount,
            Instant postedAt) {

        MessageDigest digest = sha256();
        digest.update(prevHash.bytes());
        field(digest, journalId.toString());
        field(digest, accountId.toString());
        field(digest, Long.toString(accountSeq));
        field(digest, side.name());
        field(digest, amount.amountMinor().toString());
        field(digest, amount.currency().name());
        field(digest, Long.toString(utcMicros(postedAt)));
        return Hash.of(digest.digest());
    }

    /** Microseconds since the epoch, matching the precision Postgres stores for timestamptz. */
    static long utcMicros(Instant instant) {
        return Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000L), instant.getNano() / 1_000);
    }

    private static void field(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK specification", e);
        }
    }
}
