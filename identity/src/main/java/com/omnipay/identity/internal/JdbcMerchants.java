package com.omnipay.identity.internal;

import com.omnipay.identity.IssuedKey;
import com.omnipay.identity.Merchants;
import com.omnipay.identity.UnknownMerchantException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keys look like {@code opk_<key id>_<secret>}. The id finds the row; the secret proves ownership.
 *
 * <p>The secret is 256 random bits, so a fast hash is enough. Passwords are different: people choose
 * guessable ones, which is why they need a deliberately slow hash such as Argon2.
 */
@Service
class JdbcMerchants implements Merchants {

    private static final Pattern KEY = Pattern.compile("opk_([0-9a-f]{16})_([0-9a-f]{64})");

    private record Stored(UUID merchantId, byte[] secretHash) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SecureRandom random = new SecureRandom();

    JdbcMerchants(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public IssuedKey register(String name) {
        return transaction.execute(status -> {
            UUID merchantId = UUID.randomUUID();
            jdbc.update("insert into identity.merchants (id, name) values (?,?)", merchantId, name);
            return insertKey(merchantId);
        });
    }

    @Override
    public IssuedKey issueKey(UUID merchantId) {
        Integer found = jdbc.queryForObject("select count(*) from identity.merchants where id = ?",
                Integer.class, merchantId);
        if (found == null || found == 0) {
            throw new UnknownMerchantException(merchantId);
        }
        return insertKey(merchantId);
    }

    @Override
    public boolean revokeKey(String keyId) {
        return jdbc.update("update identity.api_keys set revoked_at = now() where key_id = ?"
                + " and revoked_at is null", keyId) == 1;
    }

    @Override
    public Optional<UUID> authenticate(String apiKey) {
        Matcher parts = KEY.matcher(apiKey == null ? "" : apiKey);
        if (!parts.matches()) {
            return Optional.empty();
        }
        List<Stored> found = jdbc.query(
                "select merchant_id, secret_hash from identity.api_keys where key_id = ? and revoked_at is null",
                (rs, row) -> new Stored(rs.getObject("merchant_id", UUID.class), rs.getBytes("secret_hash")),
                parts.group(1));
        return found.stream()
                .filter(stored -> MessageDigest.isEqual(stored.secretHash(), sha256(parts.group(2))))
                .map(Stored::merchantId)
                .findFirst();
    }

    private IssuedKey insertKey(UUID merchantId) {
        String keyId = randomHex(8);
        String secret = randomHex(32);
        jdbc.update("insert into identity.api_keys (key_id, merchant_id, secret_hash) values (?,?,?)",
                keyId, merchantId, sha256(secret));
        return new IssuedKey(merchantId, keyId, "opk_" + keyId + "_" + secret);
    }

    private String randomHex(int bytes) {
        byte[] value = new byte[bytes];
        random.nextBytes(value);
        return HexFormat.of().formatHex(value);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
