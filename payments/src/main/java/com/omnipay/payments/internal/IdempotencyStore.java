package com.omnipay.payments.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One record per merchant and key, so a retried request is answered, not repeated (spec 3.2). */
@Repository
class IdempotencyStore {

    private static final Duration LOCK = Duration.ofSeconds(60);
    private static final Duration KEEP = Duration.ofHours(24);

    /** What the caller should do with this request. */
    sealed interface Claim {
        /** First time: process the payment. */
        record Fresh(UUID paymentId) implements Claim {}

        /** Finished before: send the same answer again. */
        record Replay(int status, String body) implements Claim {}

        /** Started before but never finished (a crash): report the payment as it is now. */
        record Abandoned(UUID paymentId) implements Claim {}

        /** Same key, different request. */
        record Mismatch() implements Claim {}

        /** Another request with this key is running right now. */
        record Busy() implements Claim {}
    }

    private record Stored(String hash, String status, UUID paymentId, Integer responseStatus, String body,
                          OffsetDateTime lockedUntil) {}

    private final JdbcTemplate jdbc;
    private final PaymentRepository payments;
    private final TransactionTemplate transaction;

    IdempotencyStore(JdbcTemplate jdbc, PaymentRepository payments, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Claims the key and creates the payment in ONE transaction, so there can never be a payment
     * without its key or a key without its payment.
     */
    Claim claim(UUID merchantId, String key, String requestHash, Consumer<UUID> createPayment) {
        return transaction.execute(status -> {
            OffsetDateTime now = payments.now();
            jdbc.update("delete from payments.idempotency_keys where merchant_id = ? and idem_key = ?"
                    + " and expires_at <= ?", merchantId, key, now);

            int inserted = jdbc.update("insert into payments.idempotency_keys (merchant_id, idem_key, request_hash,"
                            + " status, locked_until, expires_at) values (?,?,?,'IN_PROGRESS',?,?)"
                            + " on conflict (merchant_id, idem_key) do nothing",
                    merchantId, key, requestHash, now.plus(LOCK), now.plus(KEEP));
            if (inserted == 1) {
                UUID paymentId = UUID.randomUUID();
                createPayment.accept(paymentId);
                jdbc.update("update payments.idempotency_keys set payment_id = ?"
                        + " where merchant_id = ? and idem_key = ?", paymentId, merchantId, key);
                return new Claim.Fresh(paymentId);
            }

            Stored stored = jdbc.queryForObject(
                    "select * from payments.idempotency_keys where merchant_id = ? and idem_key = ?",
                    (rs, row) -> new Stored(rs.getString("request_hash"), rs.getString("status"),
                            rs.getObject("payment_id", UUID.class), (Integer) rs.getObject("response_status"),
                            rs.getString("response_body"), rs.getObject("locked_until", OffsetDateTime.class)),
                    merchantId, key);
            if (!stored.hash().equals(requestHash)) {
                return new Claim.Mismatch();
            }
            if (stored.status().equals("COMPLETED")) {
                return new Claim.Replay(stored.responseStatus(), stored.body());
            }
            return stored.lockedUntil().isAfter(now) ? new Claim.Busy() : new Claim.Abandoned(stored.paymentId());
        });
    }

    void complete(UUID merchantId, String key, int responseStatus, String body) {
        jdbc.update("update payments.idempotency_keys set status = 'COMPLETED', response_status = ?,"
                        + " response_body = ? where merchant_id = ? and idem_key = ?",
                responseStatus, body, merchantId, key);
    }

    static String fingerprint(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                digest.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
