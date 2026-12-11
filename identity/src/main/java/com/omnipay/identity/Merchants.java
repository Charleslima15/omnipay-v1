package com.omnipay.identity;

import java.util.Optional;
import java.util.UUID;

/** Who may call the API, and with which keys. */
public interface Merchants {

    /** Creates a merchant with its first key. */
    IssuedKey register(String name);

    /** Adds another key, so an old one can be replaced without downtime. */
    IssuedKey issueKey(UUID merchantId);

    /** Stops a key working, immediately. @return false if there is no active key with this id */
    boolean revokeKey(String keyId);

    /** The merchant a key belongs to, or empty if the key is wrong or revoked. */
    Optional<UUID> authenticate(String apiKey);
}
