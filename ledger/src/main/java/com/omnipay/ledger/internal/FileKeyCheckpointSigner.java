package com.omnipay.ledger.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * DEVELOPMENT ONLY: an Ed25519 key kept in a local file, created on first use. Anyone who can read the
 * file can forge checkpoints, which is why production must use a KMS or HSM instead.
 */
@Component
class FileKeyCheckpointSigner implements CheckpointSigner {

    private final Path directory;
    private KeyPair keys;

    FileKeyCheckpointSigner(@Value("${omnipay.ledger.checkpoint.key-dir:data/ledger/keys}") String directory) {
        this.directory = Path.of(directory);
    }

    @Override
    public String keyId() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(keys().getPublic().getEncoded());
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public String sign(byte[] payload) {
        try {
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(keys().getPrivate());
            signature.update(payload);
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign checkpoint", e);
        }
    }

    @Override
    public boolean verify(byte[] payload, String signature) {
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(keys().getPublic());
            verifier.update(payload);
            return verifier.verify(Base64.getDecoder().decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false; // a malformed signature is simply not a valid one
        }
    }

    private synchronized KeyPair keys() {
        if (keys == null) {
            keys = loadOrCreate();
        }
        return keys;
    }

    private KeyPair loadOrCreate() {
        Path privateFile = directory.resolve("checkpoint.key");
        Path publicFile = directory.resolve("checkpoint.pub");
        try {
            if (Files.exists(privateFile)) {
                KeyFactory factory = KeyFactory.getInstance("Ed25519");
                Base64.Decoder base64 = Base64.getDecoder();
                return new KeyPair(
                        factory.generatePublic(new X509EncodedKeySpec(base64.decode(Files.readString(publicFile)))),
                        factory.generatePrivate(new PKCS8EncodedKeySpec(base64.decode(Files.readString(privateFile)))));
            }
            KeyPair created = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            Files.createDirectories(directory);
            Base64.Encoder base64 = Base64.getEncoder();
            Files.writeString(publicFile, base64.encodeToString(created.getPublic().getEncoded()),
                    StandardOpenOption.CREATE_NEW);
            Files.writeString(privateFile, base64.encodeToString(created.getPrivate().getEncoded()),
                    StandardOpenOption.CREATE_NEW);
            return created;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot use checkpoint key in " + directory, e);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot use checkpoint key in " + directory, e);
        }
    }
}
