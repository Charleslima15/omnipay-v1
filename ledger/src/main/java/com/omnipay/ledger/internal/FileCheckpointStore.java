package com.omnipay.ledger.internal;

import com.omnipay.ledger.Checkpoint;
import com.omnipay.ledger.Hash;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** DEVELOPMENT ONLY: one never-overwritten file per checkpoint in a local folder. */
@Component
class FileCheckpointStore implements CheckpointStore {

    private final Path directory;

    FileCheckpointStore(@Value("${omnipay.ledger.checkpoint.store-dir:data/ledger/checkpoints}") String directory) {
        this.directory = Path.of(directory);
    }

    @Override
    public String write(Checkpoint c) {
        Properties p = new Properties();
        p.setProperty("number", Long.toString(c.number()));
        p.setProperty("firstEntryId", Long.toString(c.firstEntryId()));
        p.setProperty("lastEntryId", Long.toString(c.lastEntryId()));
        p.setProperty("entryCount", Long.toString(c.entryCount()));
        p.setProperty("merkleRoot", c.merkleRoot().toHex());
        p.setProperty("previousDigest", c.previousDigest().toHex());
        p.setProperty("createdAt", c.createdAt().toString());
        p.setProperty("keyId", c.keyId());
        p.setProperty("signature", c.signature());

        Path file = directory.resolve("checkpoint-" + c.number() + ".properties");
        try {
            Files.createDirectories(directory);
            try (OutputStream out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) {
                p.store(out, "OmniPay ledger checkpoint");
            }
            return file.toString();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write " + file, e);
        }
    }

    @Override
    public Map<Long, Checkpoint> readAll() {
        Map<Long, Checkpoint> found = new TreeMap<>();
        if (!Files.isDirectory(directory)) {
            return found;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "checkpoint-*.properties")) {
            for (Path file : files) {
                Checkpoint checkpoint = read(file);
                found.put(checkpoint.number(), checkpoint);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + directory, e);
        }
        return found;
    }

    private static Checkpoint read(Path file) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        return new Checkpoint(
                Long.parseLong(p.getProperty("number")),
                Long.parseLong(p.getProperty("firstEntryId")),
                Long.parseLong(p.getProperty("lastEntryId")),
                Long.parseLong(p.getProperty("entryCount")),
                Hash.of(HexFormat.of().parseHex(p.getProperty("merkleRoot"))),
                Hash.of(HexFormat.of().parseHex(p.getProperty("previousDigest"))),
                Instant.parse(p.getProperty("createdAt")),
                p.getProperty("keyId"),
                p.getProperty("signature"));
    }
}
