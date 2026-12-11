package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.omnipay.ledger.AccountPurpose;
import com.omnipay.ledger.AccountType;
import com.omnipay.ledger.EntryLine;
import com.omnipay.ledger.Hold;
import com.omnipay.ledger.HoldConflictException;
import com.omnipay.ledger.HoldNotActiveException;
import com.omnipay.ledger.HoldStatus;
import com.omnipay.ledger.Holds;
import com.omnipay.ledger.InsufficientFundsException;
import com.omnipay.ledger.JournalConflictException;
import com.omnipay.ledger.JournalDraft;
import com.omnipay.ledger.Ledger;
import com.omnipay.ledger.LedgerAccount;
import com.omnipay.ledger.LedgerAudit;
import com.omnipay.ledger.LedgerException;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Alice starts each test with 100.00 in her wallet. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class HoldsIT {

    private static final Duration LONG = Duration.ofMinutes(30);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Path WORK = createWorkDirectory();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        TestDatabase.connect(registry, POSTGRES);
        registry.add("omnipay.ledger.checkpoint.key-dir", () -> WORK.resolve("keys").toString());
        registry.add("omnipay.ledger.checkpoint.store-dir", () -> WORK.resolve("checkpoints").toString());
    }

    @Autowired
    Ledger ledger;

    @Autowired
    Holds holds;

    @Autowired
    LedgerAudit audit;

    private final JdbcTemplate admin = TestDatabase.admin(POSTGRES);

    private UUID clearing;
    private UUID alice;
    private UUID merchant;

    @BeforeEach
    void fundAlice() {
        clearing = open(AccountType.ASSET, AccountPurpose.PROVIDER_CLEARING);
        alice = open(AccountType.LIABILITY, AccountPurpose.WALLET);
        merchant = open(AccountType.LIABILITY, AccountPurpose.WALLET);
        ledger.post(JournalDraft.of(List.of(
                EntryLine.debit(clearing, usd("100.00")), EntryLine.credit(alice, usd("100.00")))));
    }

    @Test
    void aHoldReservesMoneyWithoutMovingIt() {
        holds.place(UUID.randomUUID(), alice, usd("80.00"), LONG);

        assertThat(ledger.balance(alice)).isEqualTo(usd("100.00"));
        assertThat(holds.available(alice)).isEqualTo(usd("20.00"));
        assertThatThrownBy(() -> ledger.post(pay("20.01"))).isInstanceOf(InsufficientFundsException.class);
        assertThatThrownBy(() -> holds.place(UUID.randomUUID(), alice, usd("20.01"), LONG))
                .isInstanceOf(InsufficientFundsException.class);
        ledger.post(pay("20.00"));
    }

    @Test
    void capturingLessThanHeldFreesTheRest() {
        UUID hold = holds.place(UUID.randomUUID(), alice, usd("80.00"), LONG).id();

        holds.capture(hold, pay("50.00"));

        assertThat(ledger.balance(alice)).isEqualTo(usd("50.00"));
        assertThat(holds.available(alice)).isEqualTo(usd("50.00"));
        assertThat(ledger.balance(merchant)).isEqualTo(usd("50.00"));
        assertThat(holds.find(hold).status()).isEqualTo(HoldStatus.CAPTURED);
        assertThat(audit.verify().problems()).isEmpty();
    }

    @Test
    void aCaptureCannotTakeMoreThanHeldOrFromAnotherAccount() {
        UUID hold = holds.place(UUID.randomUUID(), alice, usd("30.00"), LONG).id();

        assertThatThrownBy(() -> holds.capture(hold, pay("30.01"))).isInstanceOf(LedgerException.class);
        JournalDraft elsewhere = JournalDraft.of(List.of(
                EntryLine.debit(clearing, usd("1.00")), EntryLine.credit(merchant, usd("1.00"))));
        assertThatThrownBy(() -> holds.capture(hold, elsewhere)).isInstanceOf(LedgerException.class);

        assertThat(ledger.balance(alice)).isEqualTo(usd("100.00"));
        assertThat(holds.available(alice)).isEqualTo(usd("70.00"));
        assertThat(holds.find(hold).status()).isEqualTo(HoldStatus.ACTIVE);
    }

    @Test
    void releasingGivesTheMoneyBackAndEndsTheHold() {
        UUID hold = holds.place(UUID.randomUUID(), alice, usd("80.00"), LONG).id();

        holds.release(hold);
        holds.release(hold); // a retry changes nothing

        assertThat(holds.available(alice)).isEqualTo(usd("100.00"));
        assertThatThrownBy(() -> holds.capture(hold, pay("1.00"))).isInstanceOf(HoldNotActiveException.class);
    }

    @Test
    void retriesNeverReserveOrMoveTwice() {
        UUID id = UUID.randomUUID();
        Hold first = holds.place(id, alice, usd("40.00"), LONG);

        assertThat(holds.place(id, alice, usd("40.00"), LONG)).isEqualTo(first);
        assertThat(holds.available(alice)).isEqualTo(usd("60.00"));
        assertThatThrownBy(() -> holds.place(id, alice, usd("41.00"), LONG))
                .isInstanceOf(HoldConflictException.class);

        JournalDraft journal = pay("40.00");
        assertThat(holds.capture(id, journal)).isEqualTo(holds.capture(id, journal));
        assertThat(ledger.balance(alice)).isEqualTo(usd("60.00"));
        assertThatThrownBy(() -> holds.capture(id, pay("1.00"))).isInstanceOf(HoldNotActiveException.class);
        assertThatThrownBy(() -> holds.release(id)).isInstanceOf(HoldNotActiveException.class);
    }

    @Test
    void aJournalAlreadyPostedCannotCaptureAHold() {
        JournalDraft journal = pay("10.00");
        ledger.post(journal);
        UUID hold = holds.place(UUID.randomUUID(), alice, usd("10.00"), LONG).id();

        assertThatThrownBy(() -> holds.capture(hold, journal)).isInstanceOf(JournalConflictException.class);
        assertThat(holds.find(hold).status()).isEqualTo(HoldStatus.ACTIVE);
    }

    @Test
    void anOverdueHoldCannotBeCapturedAndIsExpired() {
        UUID hold = holds.place(UUID.randomUUID(), alice, usd("80.00"), LONG).id();
        admin.update("update ledger.holds set expires_at = now() - interval '1 second' where id = ?", hold);

        assertThatThrownBy(() -> holds.capture(hold, pay("80.00"))).isInstanceOf(HoldNotActiveException.class);
        assertThat(holds.expireOverdue()).isEqualTo(1);

        assertThat(holds.find(hold).status()).isEqualTo(HoldStatus.EXPIRED);
        assertThat(holds.available(alice)).isEqualTo(usd("100.00"));
    }

    @Test
    void concurrentHoldsNeverReserveMoreThanTheBalance() throws Exception {
        List<Callable<Boolean>> attempts = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            attempts.add(() -> {
                try {
                    holds.place(UUID.randomUUID(), alice, usd("10.00"), LONG);
                    return true;
                } catch (InsufficientFundsException e) {
                    return false;
                }
            });
        }

        assertThat(run(attempts)).filteredOn(placed -> placed).hasSize(10);
        assertThat(holds.available(alice)).isEqualTo(usd("0.00"));
    }

    @Test
    void whenCaptureAndReleaseRaceExactlyOneWins() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID hold = holds.place(UUID.randomUUID(), alice, usd("1.00"), LONG).id();
            JournalDraft journal = pay("1.00");

            List<Boolean> outcomes = run(List.of(
                    () -> succeeds(() -> holds.capture(hold, journal)),
                    () -> succeeds(() -> holds.release(hold))));

            assertThat(outcomes).containsExactlyInAnyOrder(true, false);
        }
        assertThat(holds.available(alice)).isEqualTo(ledger.balance(alice));
        assertThat(audit.verify().problems()).isEmpty();
    }

    @Test
    void aClosedHoldCannotBeReopenedAndATamperedHeldAmountIsReported() {
        UUID hold = holds.place(UUID.randomUUID(), alice, usd("5.00"), LONG).id();
        holds.release(hold);

        assertThatThrownBy(() -> admin.update(
                "update ledger.holds set status = 'ACTIVE', closed_at = null where id = ?", hold))
                .hasMessageContaining("already closed");

        admin.update("update ledger.account_balances set held_minor = 100 where account_id = ?", alice);
        assertThat(audit.verify().problems()).anyMatch(p -> p.contains("held amount does not match"));
        admin.update("update ledger.account_balances set held_minor = 0 where account_id = ?", alice);
    }

    // ----- helpers -----

    private JournalDraft pay(String amount) {
        return JournalDraft.of(List.of(
                EntryLine.debit(alice, usd(amount)), EntryLine.credit(merchant, usd(amount))));
    }

    private UUID open(AccountType type, AccountPurpose purpose) {
        LedgerAccount account = LedgerAccount.create(type, purpose, Currency.USD);
        ledger.openAccount(account);
        return account.id();
    }

    private static Money usd(String amount) {
        return Money.parse(amount, Currency.USD);
    }

    private static boolean succeeds(Runnable action) {
        try {
            action.run();
            return true;
        } catch (HoldNotActiveException e) {
            return false;
        }
    }

    private static <T> List<T> run(List<Callable<T>> tasks) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<T> results = new ArrayList<>();
            for (Future<T> future : executor.invokeAll(tasks)) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static Path createWorkDirectory() {
        try {
            return Files.createTempDirectory("omnipay-holds");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
