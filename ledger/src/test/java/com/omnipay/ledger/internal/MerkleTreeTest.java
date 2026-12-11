package com.omnipay.ledger.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.omnipay.ledger.Hash;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class MerkleTreeTest {

    private static List<Hash> leaves(int count) {
        List<Hash> leaves = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            byte[] bytes = new byte[32];
            bytes[0] = (byte) i;
            leaves.add(Hash.of(bytes));
        }
        return leaves;
    }

    @Test
    void sameLeavesGiveTheSameRoot() {
        assertThat(MerkleTree.root(leaves(7))).isEqualTo(MerkleTree.root(leaves(7)));
    }

    @Test
    void changingRemovingOrReorderingAnyLeafChangesTheRoot() {
        Hash root = MerkleTree.root(leaves(7));
        for (int i = 0; i < 7; i++) {
            List<Hash> changed = leaves(7);
            changed.set(i, Hash.GENESIS);
            assertThat(MerkleTree.root(changed)).isNotEqualTo(root);

            List<Hash> removed = leaves(7);
            removed.remove(i);
            assertThat(MerkleTree.root(removed)).isNotEqualTo(root);
        }
        List<Hash> reordered = leaves(7);
        Collections.swap(reordered, 0, 1);
        assertThat(MerkleTree.root(reordered)).isNotEqualTo(root);
    }

    @Test
    void repeatingTheLastLeafIsNotTheSameAsHavingAnOddNumber() {
        List<Hash> padded = leaves(3);
        padded.add(padded.get(2));
        assertThat(MerkleTree.root(padded)).isNotEqualTo(MerkleTree.root(leaves(3)));
    }

    @Test
    void anEmptyTreeIsRefused() {
        assertThatThrownBy(() -> MerkleTree.root(List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
