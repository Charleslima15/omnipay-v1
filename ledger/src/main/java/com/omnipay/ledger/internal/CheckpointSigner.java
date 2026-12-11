package com.omnipay.ledger.internal;

/** Signs checkpoints. Production will implement this with a KMS or HSM, so the key never leaves it. */
interface CheckpointSigner {

    String keyId();

    String sign(byte[] payload);

    boolean verify(byte[] payload, String signature);
}
