package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.omnipay.ledger.AccountPurpose;
import com.omnipay.ledger.AccountType;
import com.omnipay.ledger.Checkpoint;
import com.omnipay.ledger.EntryLine;
import com.omnipay.ledger.JournalDraft;
import com.omnipay.ledger.Ledger;
import com.omnipay.ledger.LedgerAccount;
import com.omnipay.ledger.LedgerAudit;
import com.omnipay.ledger.VerificationReport;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Plays the attacker: switches the database's protections off, tampers, and checks the verifier notices.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class LedgerAuditIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Path WORK = createWorkDirectory();
    private static final Path STORE = WORK.resolve("checkpoints");

    @DynamicPropertySource
    static void checkpointFolders(DynamicPropertyRegistry registry) {
        registry.add("omnipay.ledger.checkpoint.key-dir", () -> WORK.resolve("keys").toString());
        registry.add("omnipay.ledger.checkpoint.store-dir", STORE::toString);
    }

    @Autowired
    Ledger ledger;

    @Autowired
    LedgerAudit audit;

    @Autowired
    JdbcTemplate jdbc;

    private UUID clearing;
    private UUID alice;

    @BeforeEach
    void startWithAnEmptyLedger() throws IOException {
        withoutProtections(() -> jdbc.execute("truncate ledger.checkpoints, ledger.entries, ledger.journals,"
                + " ledger.account_balances, ledger.accounts"));
        if (Files.isDirectory(STORE)) {
            try (Stream<Path> files = Files.list(STORE)) {
                for (Path file : files.toList()) {
                    Files.delete(file);
                }
            }
        }
        clearing = open(AccountType.ASSET, AccountPurpose.PROVIDER_CLEARING);
        alice = open(AccountType.LIABILITY, AccountPurpose.WALLET);
    }

    @Test
    void anUntouchedLedgerVerifiesAndCheckpointsChainTogether() {
        deposit("10.00");
        Checkpoint first = audit.checkpoint().orElseThrow();
        assertThat(audit.checkpoint()).as("nothing new to seal").isEmpty();

        deposit("5.00");
        assertThat(audit.verify().uncheckpointedEntries()).isEqualTo(2);
        Checkpoint second = audit.checkpoint().orElseThrow();

        assertThat(first.number()).isEqualTo(1);
        assertThat(second.number()).isEqualTo(2);
        assertThat(second.firstEntryId()).isEqualTo(first.lastEntryId() + 1);

        VerificationReport report = audit.verify();
        assertThat(report.problems()).isEmpty();
        assertThat(report.entriesChecked()).isEqualTo(4);
        assertThat(report.uncheckpointedEntries()).isZero();
    }

    @Test
    void anEditedAmountIsDetected() {
        deposit("10.00");
        audit.checkpoint();

        withoutProtections(() -> jdbc.update("update ledger.entries set amount_minor = 999999"));

        assertThat(audit.verify().problems()).anyMatch(p -> p.contains("chain broken"));
    }

    @Test
    void aTamperedOrDeletedBalanceIsDetected() {
        deposit("10.00");

        jdbc.update("update ledger.account_balances set balance_minor = 1000000 where account_id = ?", alice);
        assertThat(audit.verify().problems()).anyMatch(p -> p.contains("balance row does not match"));

        jdbc.update("delete from ledger.account_balances where account_id = ?", alice);
        assertThat(audit.verify().problems()).anyMatch(p -> p.contains("has no balance row"));
    }

    @Test
    void cleanlyErasingTheLatestPaymentIsCaughtOnlyByTheCheckpoint() {
        deposit("10.00");
        UUID erased = deposit("5.00");
        audit.checkpoint();

        // A careful attacker removes the whole journal AND rewinds both balance rows to match.
        withoutProtections(() -> {
            jdbc.update("delete from ledger.entries where journal_id = ?", erased);
            jdbc.update("delete from ledger.journals where id = ?", erased);
            jdbc.update("update ledger.account_balances b set balance_minor = 1000, last_seq = 1, last_hash ="
                    + " (select entry_hash from ledger.entries e where e.account_id = b.account_id and account_seq = 1)");
        });

        assertThat(audit.verify().problems())
                .singleElement()
                .asString()
                .contains("no longer match what was sealed");
    }

    @Test
    void alteringOrDeletingACheckpointIsDetected() throws IOException {
        deposit("10.00");
        audit.checkpoint();

        withoutProtections(() -> jdbc.update("update ledger.checkpoints set entry_count = 99"));
        assertThat(audit.verify().problems()).anyMatch(p -> p.contains("differs between"));

        Files.delete(STORE.resolve("checkpoint-1.properties"));
        assertThat(audit.verify().problems()).anyMatch(p -> p.contains("no off-site copy"));
    }

    @Test
    void checkpointsTakenDuringHeavyPostingMissNothing() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> work = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                work.add(executor.submit(() -> deposit("1.00")));
                if (i % 10 == 0) {
                    work.add(executor.submit(() -> audit.checkpoint()));
                }
            }
            for (Future<?> task : work) {
                task.get();
            }
        }
        audit.checkpoint();

        VerificationReport report = audit.verify();
        assertThat(report.problems()).isEmpty();
        assertThat(report.entriesChecked()).isEqualTo(200);
        assertThat(report.uncheckpointedEntries()).isZero();
    }

    // ----- helpers -----

    private UUID open(AccountType type, AccountPurpose purpose) {
        LedgerAccount account = LedgerAccount.create(type, purpose, Currency.USD);
        ledger.openAccount(account);
        return account.id();
    }

    private UUID deposit(String amount) {
        Money money = Money.parse(amount, Currency.USD);
        JournalDraft journal = JournalDraft.of(
                List.of(EntryLine.debit(clearing, money), EntryLine.credit(alice, money)));
        ledger.post(journal);
        return journal.journalId();
    }

    /** What someone with full database rights could do. */
    private void withoutProtections(Runnable attack) {
        List<String> tables = List.of("ledger.entries", "ledger.journals", "ledger.checkpoints");
        tables.forEach(t -> jdbc.execute("alter table " + t + " disable trigger user"));
        try {
            attack.run();
        } finally {
            tables.forEach(t -> jdbc.execute("alter table " + t + " enable trigger user"));
        }
    }

    private static Path createWorkDirectory() {
        try {
            return Files.createTempDirectory("omnipay-audit");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
