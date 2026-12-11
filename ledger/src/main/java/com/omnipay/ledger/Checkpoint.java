package com.omnipay.ledger;

import java.time.Instant;

/**
 * A signed summary of one batch of entries (spec 2.2 invariant 4).
 *
 * @param number         1, 2, 3 ... with no gaps
 * @param merkleRoot     one hash standing for every entry hash in the batch
 * @param previousDigest digest of the checkpoint before this one, so checkpoints form a chain too
 * @param signature      Base64 signature over all the fields above
 */
public record Checkpoint(
        long number,
        long firstEntryId,
        long lastEntryId,
        long entryCount,
        Hash merkleRoot,
        Hash previousDigest,
        Instant createdAt,
        String keyId,
        String signature) {
}
