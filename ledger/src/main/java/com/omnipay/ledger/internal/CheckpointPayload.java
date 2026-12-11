package com.omnipay.ledger.internal;

import com.omnipay.ledger.Checkpoint;
import com.omnipay.ledger.Hash;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** The exact bytes a checkpoint's signature covers, with length-prefixed fields. */
final class CheckpointPayload {

    private CheckpointPayload() {}

    static byte[] bytes(Checkpoint c) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF(Long.toString(c.number()));
            out.writeUTF(Long.toString(c.firstEntryId()));
            out.writeUTF(Long.toString(c.lastEntryId()));
            out.writeUTF(Long.toString(c.entryCount()));
            out.writeUTF(c.merkleRoot().toHex());
            out.writeUTF(c.previousDigest().toHex());
            out.writeUTF(c.createdAt().toString());
            out.writeUTF(c.keyId());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buffer.toByteArray();
    }

    /** The value the next checkpoint stores as its previousDigest. */
    static Hash digest(Checkpoint c) {
        try {
            return Hash.of(MessageDigest.getInstance("SHA-256").digest(bytes(c)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
