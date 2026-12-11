package com.omnipay.ledger.internal;

import com.omnipay.ledger.AccountType;
import com.omnipay.ledger.ChainVerifier;
import com.omnipay.ledger.Checkpoint;
import com.omnipay.ledger.Hash;
import com.omnipay.ledger.LedgerAudit;
import com.omnipay.ledger.LedgerEntry;
import com.omnipay.ledger.VerificationReport;
import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class JdbcLedgerAudit implements LedgerAudit {

    private final JdbcTemplate jdbc;
    private final CheckpointSigner signer;
    private final CheckpointStore store;
    private final TransactionTemplate transaction;
    private final TransactionTemplate snapshot;
    private final Clock clock = Clock.systemUTC();

    JdbcLedgerAudit(JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                    CheckpointSigner signer, CheckpointStore store) {
        this.jdbc = jdbc;
        this.signer = signer;
        this.store = store;
        this.transaction = new TransactionTemplate(transactionManager);
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    @Override
    public Optional<Checkpoint> checkpoint() {
        long highestId = highestSettledEntryId();

        return transaction.execute(status -> {
            // One checkpoint writer at a time, and never while a verification is reading.
            jdbc.execute("lock table ledger.checkpoint_lock in exclusive mode");

            Optional<Checkpoint> previous = databaseCheckpoints().values().stream().reduce((a, b) -> b);
            long after = previous.map(Checkpoint::lastEntryId).orElse(0L);

            List<EntryRef> batch = entryRefs(after + 1, highestId);
            if (batch.isEmpty()) {
                return Optional.<Checkpoint>empty();
            }

            Checkpoint unsigned = new Checkpoint(
                    previous.map(p -> p.number() + 1).orElse(1L),
                    after + 1,
                    batch.get(batch.size() - 1).id(),
                    batch.size(),
                    MerkleTree.root(batch.stream().map(EntryRef::hash).toList()),
                    previous.map(CheckpointPayload::digest).orElse(Hash.GENESIS),
                    clock.instant().truncatedTo(ChronoUnit.MICROS),
                    signer.keyId(),
                    "");
            Checkpoint signed = withSignature(unsigned, signer.sign(CheckpointPayload.bytes(unsigned)));

            String location = store.write(signed); // if this fails, the row below is never inserted
            jdbc.update("insert into ledger.checkpoints (number, first_entry_id, last_entry_id, entry_count,"
                            + " merkle_root, previous_digest, created_at, key_id, signature, location)"
                            + " values (?,?,?,?,?,?,?,?,?,?)",
                    signed.number(), signed.firstEntryId(), signed.lastEntryId(), signed.entryCount(),
                    signed.merkleRoot().bytes(), signed.previousDigest().bytes(),
                    OffsetDateTime.ofInstant(signed.createdAt(), ZoneOffset.UTC),
                    signed.keyId(), signed.signature(), location);
            return Optional.of(signed);
        });
    }

    /**
     * Entry ids are handed out when a row is inserted, but transactions can commit out of order. A short
     * table lock waits for every in-flight insert, so no smaller id can appear after we read the maximum.
     */
    private long highestSettledEntryId() {
        return transaction.execute(status ->
                jdbc.queryForObject("select ledger.settled_entry_id()", Long.class));
    }

    @Override
    public VerificationReport verify() {
        return snapshot.execute(status -> {
            // Taken before the first query, so the snapshot includes any checkpoint just being written.
            jdbc.execute("lock table ledger.checkpoint_lock in share mode");

            List<String> problems = new ArrayList<>();
            long entries = verifyAccounts(problems);
            verifyJournals(problems);
            verifyHolds(problems);

            Map<Long, Checkpoint> inDatabase = databaseCheckpoints();
            long covered = verifyCheckpoints(inDatabase, store.readAll(), problems);
            long uncovered = jdbc.queryForObject("select count(*) from ledger.entries where id > ?",
                    Long.class, covered);
            return new VerificationReport(problems, entries, inDatabase.size(), uncovered);
        });
    }

    /** Each account's hash chain, and whether its stored balance agrees with its entries. */
    private long verifyAccounts(List<String> problems) {
        long checked = 0;
        // LEFT JOIN: an account whose balance row was deleted must still be checked.
        List<StoredBalance> balances = jdbc.query(
                "select a.id, a.account_type, b.balance_minor, b.last_seq, b.last_hash from ledger.accounts a"
                        + " left join ledger.account_balances b on b.account_id = a.id order by a.id",
                (rs, row) -> storedBalance(rs));

        for (StoredBalance stored : balances) {
            List<LedgerEntry> entries = jdbc.query(
                    "select * from ledger.entries where account_id = ? order by account_seq",
                    (rs, row) -> JdbcLedger.toEntry(rs), stored.accountId());
            checked += entries.size();

            ChainVerifier.Result chain = ChainVerifier.verify(entries);
            if (!chain.valid()) {
                problems.add("Account %s: chain broken at seq %d: %s"
                        .formatted(stored.accountId(), chain.failedAtSeq(), chain.reason()));
            }
            if (stored.balance() == null) {
                problems.add("Account %s has no balance row".formatted(stored.accountId()));
                continue;
            }

            BigInteger balance = BigInteger.ZERO;
            for (LedgerEntry e : entries) {
                BigInteger amount = e.amount().amountMinor();
                balance = e.side() == stored.type().normalSide() ? balance.add(amount) : balance.subtract(amount);
            }
            long lastSeq = entries.isEmpty() ? 0 : entries.get(entries.size() - 1).accountSeq();
            Hash lastHash = entries.isEmpty() ? Hash.GENESIS : entries.get(entries.size() - 1).hash();
            if (!balance.equals(stored.balance()) || lastSeq != stored.lastSeq() || !lastHash.equals(stored.lastHash())) {
                problems.add("Account %s: stored balance row does not match its entries".formatted(stored.accountId()));
            }
        }
        return checked;
    }

    /** Rechecked here in case someone switched the database trigger off. */
    private void verifyJournals(List<String> problems) {
        jdbc.query("select distinct journal_id from ledger.entries group by journal_id, currency"
                        + " having sum(case when side = 'DEBIT' then amount_minor else -amount_minor end) <> 0",
                (rs, row) -> rs.getObject("journal_id", UUID.class))
                .forEach(id -> problems.add("Journal %s is not balanced".formatted(id)));
    }

    /** The held amount on each balance row must equal that account's active holds. */
    private void verifyHolds(List<String> problems) {
        jdbc.query("select b.account_id from ledger.account_balances b left join ledger.holds h"
                        + " on h.account_id = b.account_id and h.status = 'ACTIVE'"
                        + " group by b.account_id, b.held_minor having b.held_minor <> coalesce(sum(h.amount_minor), 0)",
                (rs, row) -> rs.getObject("account_id", UUID.class))
                .forEach(id -> problems.add("Account %s: held amount does not match its active holds".formatted(id)));
    }

    /** @return the highest entry id protected by a checkpoint */
    private long verifyCheckpoints(Map<Long, Checkpoint> inDatabase, Map<Long, Checkpoint> offSite,
                                   List<String> problems) {
        TreeSet<Long> numbers = new TreeSet<>(inDatabase.keySet());
        numbers.addAll(offSite.keySet());

        long expectedNumber = 1;
        Hash expectedPrevious = Hash.GENESIS;
        long covered = 0;

        for (long number : numbers) {
            if (number != expectedNumber) {
                problems.add("Checkpoint %d is missing".formatted(expectedNumber));
            }
            Checkpoint copy = offSite.get(number);
            Checkpoint row = inDatabase.get(number);
            if (copy == null) {
                problems.add("Checkpoint %d has no off-site copy".formatted(number));
            }
            if (row == null) {
                problems.add("Checkpoint %d is missing from the database".formatted(number));
            }
            if (copy != null && row != null && !copy.equals(row)) {
                problems.add("Checkpoint %d differs between the database and the off-site copy".formatted(number));
            }

            Checkpoint trusted = copy != null ? copy : row; // the off-site copy is the harder one to alter
            if (!signer.verify(CheckpointPayload.bytes(trusted), trusted.signature())) {
                problems.add("Checkpoint %d has an invalid signature".formatted(number));
            }
            if (!trusted.previousDigest().equals(expectedPrevious) || trusted.firstEntryId() != covered + 1) {
                problems.add("Checkpoint %d does not follow on from the one before".formatted(number));
            }

            List<Hash> hashes = entryRefs(trusted.firstEntryId(), trusted.lastEntryId()).stream()
                    .map(EntryRef::hash)
                    .toList();
            if (hashes.size() != trusted.entryCount() || !MerkleTree.root(hashes).equals(trusted.merkleRoot())) {
                problems.add("Checkpoint %d: entries %d to %d no longer match what was sealed"
                        .formatted(number, trusted.firstEntryId(), trusted.lastEntryId()));
            }

            expectedNumber = number + 1;
            expectedPrevious = CheckpointPayload.digest(trusted);
            covered = trusted.lastEntryId();
        }
        return covered;
    }

    private Map<Long, Checkpoint> databaseCheckpoints() {
        Map<Long, Checkpoint> found = new TreeMap<>();
        jdbc.query("select * from ledger.checkpoints order by number", (rs, row) -> toCheckpoint(rs))
                .forEach(c -> found.put(c.number(), c));
        return found;
    }

    private List<EntryRef> entryRefs(long fromId, long toId) {
        return jdbc.query("select id, entry_hash from ledger.entries where id between ? and ? order by id",
                (rs, row) -> new EntryRef(rs.getLong("id"), Hash.of(rs.getBytes("entry_hash"))), fromId, toId);
    }

    private static Checkpoint toCheckpoint(ResultSet rs) throws SQLException {
        return new Checkpoint(
                rs.getLong("number"),
                rs.getLong("first_entry_id"),
                rs.getLong("last_entry_id"),
                rs.getLong("entry_count"),
                Hash.of(rs.getBytes("merkle_root")),
                Hash.of(rs.getBytes("previous_digest")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getString("key_id"),
                rs.getString("signature"));
    }

    private static StoredBalance storedBalance(ResultSet rs) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        AccountType type = AccountType.valueOf(rs.getString("account_type"));
        if (rs.getBigDecimal("balance_minor") == null) {
            return new StoredBalance(id, type, null, 0, null);
        }
        return new StoredBalance(id, type, rs.getBigDecimal("balance_minor").toBigIntegerExact(),
                rs.getLong("last_seq"), Hash.of(rs.getBytes("last_hash")));
    }

    private static Checkpoint withSignature(Checkpoint c, String signature) {
        return new Checkpoint(c.number(), c.firstEntryId(), c.lastEntryId(), c.entryCount(), c.merkleRoot(),
                c.previousDigest(), c.createdAt(), c.keyId(), signature);
    }

    private record EntryRef(long id, Hash hash) {}

    private record StoredBalance(UUID accountId, AccountType type, BigInteger balance, long lastSeq, Hash lastHash) {}
}
