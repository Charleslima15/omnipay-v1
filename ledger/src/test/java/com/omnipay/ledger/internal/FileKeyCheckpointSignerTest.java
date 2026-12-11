package com.omnipay.ledger.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileKeyCheckpointSignerTest {

    @TempDir
    Path directory;

    private final byte[] payload = "checkpoint".getBytes(StandardCharsets.UTF_8);

    @Test
    void aSignatureSurvivesARestartAndRejectsAlteredData() {
        String signature = new FileKeyCheckpointSigner(directory.toString()).sign(payload);

        // A new instance, as after a restart, loads the same key from disk.
        FileKeyCheckpointSigner reloaded = new FileKeyCheckpointSigner(directory.toString());

        assertThat(reloaded.verify(payload, signature)).isTrue();
        assertThat(reloaded.verify("checkpoinT".getBytes(StandardCharsets.UTF_8), signature)).isFalse();
        assertThat(reloaded.verify(payload, "not a signature")).isFalse();
    }

    @Test
    void anotherKeyCannotForgeASignature() {
        FileKeyCheckpointSigner ours = new FileKeyCheckpointSigner(directory.resolve("ours").toString());
        FileKeyCheckpointSigner theirs = new FileKeyCheckpointSigner(directory.resolve("theirs").toString());

        assertThat(ours.verify(payload, theirs.sign(payload))).isFalse();
        assertThat(ours.keyId()).isNotEqualTo(theirs.keyId());
    }
}
