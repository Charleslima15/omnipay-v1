package com.omnipay.ledger.internal;

import com.omnipay.ledger.Hash;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Combines many hashes into one root by hashing them in pairs, level by level.
 *
 * <p>Leaves and inner nodes are hashed with different prefixes so one can never be passed off as the
 * other. A node without a partner moves up unchanged (duplicating it would let two different lists
 * share a root).
 */
final class MerkleTree {

    private static final byte LEAF = 0x00;
    private static final byte NODE = 0x01;

    private MerkleTree() {}

    static Hash root(List<Hash> entryHashes) {
        if (entryHashes.isEmpty()) {
            throw new IllegalArgumentException("A Merkle tree needs at least one leaf");
        }
        List<byte[]> level = new ArrayList<>();
        for (Hash hash : entryHashes) {
            level.add(sha256(LEAF, hash.bytes()));
        }
        while (level.size() > 1) {
            List<byte[]> parents = new ArrayList<>();
            for (int i = 0; i + 1 < level.size(); i += 2) {
                parents.add(sha256(NODE, level.get(i), level.get(i + 1)));
            }
            if (level.size() % 2 == 1) {
                parents.add(level.get(level.size() - 1));
            }
            level = parents;
        }
        return Hash.of(level.get(0));
    }

    private static byte[] sha256(byte prefix, byte[]... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(prefix);
            for (byte[] part : parts) {
                digest.update(part);
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
