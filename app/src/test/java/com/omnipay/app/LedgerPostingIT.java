package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.omnipay.ledger.AccountPurpose;
import com.omnipay.ledger.AccountType;
import com.omnipay.ledger.ChainVerifier;
import com.omnipay.ledger.EntryLine;
import com.omnipay.ledger.InsufficientFundsException;
import com.omnipay.ledger.JournalConflictException;
import com.omnipay.ledger.JournalDraft;
import com.omnipay.ledger.Ledger;
import com.omnipay.ledger.LedgerAccount;
import com.omnipay.ledger.LedgerEntry;
import com.omnipay.ledger.LedgerException;
import com.omnipay.ledger.UnknownAccountException;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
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

/** Posting through the real application, against a real Postgres. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class LedgerPostingIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.connect(registry, POSTGRES);
    }

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcTemplate jdbc;

    private UUID clearing; // money held at a provider (asset)
    private UUID alice;    // what we owe Alice (liability)
    private UUID bob;      // what we owe Bob (liability)

    @BeforeEach
    void openAccounts() {
        clearing = open(AccountType.ASSET, AccountPurpose.PROVIDER_CLEARING);
        alice = open(AccountType.LIABILITY, AccountPurpose.WALLET);
        bob = open(AccountType.LIABILITY, AccountPurpose.WALLET);
    }

    @Test
    void postingRecordsEntriesAndUpdatesBalances() {
        ledger.post(deposit(alice, "100.00"));
        ledger.post(transfer(alice, bob, "30.00"));

        assertThat(ledger.balance(clearing)).isEqualTo(usd("100.00"));
        assertThat(ledger.balance(alice)).isEqualTo(usd("70.00"));
        assertThat(ledger.balance(bob)).isEqualTo(usd("30.00"));
        assertThat(ledger.entries(alice)).extracting(LedgerEntry::accountSeq).containsExactly(1L, 2L);
        // Entries read back from the database still hash correctly.
        assertThat(ChainVerifier.verify(ledger.entries(alice)).valid()).isTrue();
    }

    @Test
    void anOverdraftIsRefusedAndLeavesNothingBehind() {
        ledger.post(deposit(alice, "10.00"));
        JournalDraft tooMuch = transfer(alice, bob, "10.01");

        assertThatThrownBy(() -> ledger.post(tooMuch)).isInstanceOf(InsufficientFundsException.class);

        assertThat(ledger.balance(alice)).isEqualTo(usd("10.00"));
        assertThat(ledger.entries(alice)).hasSize(1);
        assertThat(ledger.entries(bob)).isEmpty();
        assertThat(journalCount(tooMuch.journalId())).isZero();
    }

    @Test
    void postingTheSameJournalTwiceMovesMoneyOnce() {
        ledger.post(deposit(alice, "50.00"));
        JournalDraft payment = transfer(alice, bob, "20.00");

        List<LedgerEntry> first = ledger.post(payment);
        List<LedgerEntry> retry = ledger.post(payment);

        assertThat(retry).isEqualTo(first);
        assertThat(ledger.balance(bob)).isEqualTo(usd("20.00"));
    }

    @Test
    void reusingAJournalIdForSomethingElseIsRefused() {
        ledger.post(deposit(alice, "50.00"));
        JournalDraft payment = transfer(alice, bob, "20.00");
        ledger.post(payment);
        JournalDraft impostor = new JournalDraft(payment.journalId(), transfer(alice, bob, "25.00").lines(), null);

        assertThatThrownBy(() -> ledger.post(impostor)).isInstanceOf(JournalConflictException.class);
        assertThat(ledger.balance(bob)).isEqualTo(usd("20.00"));
    }

    @Test
    void aReversalRestoresBalancesAndCannotHappenTwice() {
        ledger.post(deposit(alice, "50.00"));
        JournalDraft payment = transfer(alice, bob, "20.00");
        ledger.post(payment);

        ledger.post(payment.reverse());

        assertThat(ledger.balance(alice)).isEqualTo(usd("50.00"));
        assertThat(ledger.balance(bob)).isEqualTo(usd("0.00"));
        assertThatThrownBy(() -> ledger.post(payment.reverse()))
                .isInstanceOf(LedgerException.class)
                .hasMessageContaining("already been reversed");
    }

    @Test
    void unknownAccountsAndWrongCurrenciesAreRefused() {
        assertThatThrownBy(() -> ledger.post(deposit(UUID.randomUUID(), "1.00")))
                .isInstanceOf(UnknownAccountException.class);

        Money naira = Money.parse("1.00", Currency.NGN);
        JournalDraft wrongCurrency = JournalDraft.of(
                List.of(EntryLine.debit(clearing, naira), EntryLine.credit(alice, naira)));
        assertThatThrownBy(() -> ledger.post(wrongCurrency))
                .isInstanceOf(LedgerException.class)
                .hasMessageContaining("is in USD");
    }

    @Test
    void concurrentSpendingNeverOverdraws() throws Exception {
        ledger.post(deposit(alice, "100.00"));

        // 50 simultaneous attempts to spend 10.00 from a wallet that can afford exactly 10 of them.
        List<Boolean> outcomes = runConcurrently(50, i -> () -> {
            try {
                ledger.post(transfer(alice, bob, "10.00"));
                return true;
            } catch (InsufficientFundsException e) {
                return false;
            }
        });

        assertThat(outcomes).filteredOn(ok -> ok).hasSize(10);
        assertThat(ledger.balance(alice)).isEqualTo(usd("0.00"));
        assertThat(ledger.balance(bob)).isEqualTo(usd("100.00"));
        assertThat(ChainVerifier.verify(ledger.entries(alice)).valid()).isTrue();
        assertThat(ChainVerifier.verify(ledger.entries(bob)).valid()).isTrue();
    }

    @Test
    void transfersInOppositeDirectionsDoNotDeadlock() throws Exception {
        ledger.post(deposit(alice, "1000.00"));
        ledger.post(deposit(bob, "1000.00"));

        runConcurrently(100, i -> () -> {
            ledger.post(i % 2 == 0 ? transfer(alice, bob, "1.00") : transfer(bob, alice, "1.00"));
            return true;
        });

        assertThat(ledger.balance(alice)).isEqualTo(usd("1000.00"));
        assertThat(ledger.balance(bob)).isEqualTo(usd("1000.00"));
        assertThat(ledger.entries(alice)).hasSize(101);
        assertThat(ChainVerifier.verify(ledger.entries(alice)).valid()).isTrue();
    }

    @Test
    void simultaneousRetriesOfOneJournalMoveMoneyOnce() throws Exception {
        ledger.post(deposit(alice, "100.00"));
        JournalDraft payment = transfer(alice, bob, "10.00");

        runConcurrently(20, i -> () -> ledger.post(payment));

        assertThat(ledger.balance(bob)).isEqualTo(usd("10.00"));
        assertThat(ledger.entries(bob)).hasSize(1);
    }

    // ----- helpers -----

    private UUID open(AccountType type, AccountPurpose purpose) {
        LedgerAccount account = LedgerAccount.create(type, purpose, Currency.USD);
        ledger.openAccount(account);
        return account.id();
    }

    private JournalDraft deposit(UUID wallet, String amount) {
        return JournalDraft.of(List.of(
                EntryLine.debit(clearing, usd(amount)), EntryLine.credit(wallet, usd(amount))));
    }

    private static JournalDraft transfer(UUID from, UUID to, String amount) {
        // A wallet is a liability: debiting it lowers what we owe, crediting it raises it.
        return JournalDraft.of(List.of(EntryLine.debit(from, usd(amount)), EntryLine.credit(to, usd(amount))));
    }

    private static Money usd(String amount) {
        return Money.parse(amount, Currency.USD);
    }

    private int journalCount(UUID journalId) {
        return jdbc.queryForObject("select count(*) from ledger.journals where id = ?", Integer.class, journalId);
    }

    private interface Task<T> {
        Callable<T> create(int index);
    }

    /** Runs the tasks on virtual threads and rethrows the first failure. */
    private static <T> List<T> runConcurrently(int count, Task<T> task) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<T>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                calls.add(task.create(i));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : executor.invokeAll(calls)) {
                results.add(future.get());
            }
            return results;
        }
    }
}
