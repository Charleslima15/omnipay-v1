package com.omnipay.identity;

import java.util.UUID;

/**
 * A newly created key. This is the only moment the full key exists on our side; it cannot be shown again.
 */
public record IssuedKey(UUID merchantId, String keyId, String apiKey) {

    /** Records print every field by default; this one must never reach a log. */
    @Override
    public String toString() {
        return "IssuedKey[merchantId=" + merchantId + ", keyId=" + keyId + ", apiKey=REDACTED]";
    }
}
