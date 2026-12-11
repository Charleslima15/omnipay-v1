package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnipay.identity.IssuedKey;
import com.omnipay.identity.Merchants;
import com.omnipay.payments.PaymentReconciliation;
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
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real HTTP handling, real database, simulated provider. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PaymentsApiIT {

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
    MockMvc http;

    @Autowired
    ObjectMapper json;

    @Autowired
    PaymentReconciliation reconciliation;

    private final JdbcTemplate admin = TestDatabase.admin(POSTGRES);

    @Autowired
    Merchants merchants;

    private UUID merchant;
    private String bearer;

    @BeforeEach
    void newMerchant() {
        IssuedKey key = merchants.register("Test shop");
        merchant = key.merchantId();
        bearer = "Bearer " + key.apiKey();
    }

    @Test
    void aSuccessfulPaymentIsCapturedRecordedAndCredited() throws Exception {
        MvcResult created = create("key-1", "5000", "XAF")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andReturn();
        String id = id(created);

        balance("XAF", "5000");
        http.perform(get("/v1/payments/" + id + "/events").header("Authorization", bearer))
                .andExpect(jsonPath("$[*].to").value(org.hamcrest.Matchers.contains(
                        "CREATED", "PROCESSING", "AUTHORIZED", "CAPTURED")));
        assertThat(count("select count(*) from payments.outbox where aggregate_id = ?::uuid", id)).isEqualTo(4);
    }

    @Test
    void aRetryReturnsTheSameAnswerAndChargesOnce() throws Exception {
        String first = create("key-1", "5000", "XAF").andReturn().getResponse().getContentAsString();

        create("key-1", "5000", "XAF")
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString()).isEqualTo(first));

        balance("XAF", "5000");
    }

    @Test
    void reusingAKeyForADifferentRequestIsRefused() throws Exception {
        create("key-1", "5000", "XAF").andExpect(status().isCreated());

        create("key-1", "6000", "XAF").andExpect(status().isUnprocessableEntity());
    }

    @Test
    void anUnfinishedRequestIsReportedBusyAndLaterAnsweredWithoutChargingAgain() throws Exception {
        create("key-1", "5000", "XAF").andExpect(status().isCreated());
        admin.update("update payments.idempotency_keys set status = 'IN_PROGRESS',"
                + " locked_until = now() + interval '1 minute' where merchant_id = ?", merchant);

        create("key-1", "5000", "XAF")
                .andExpect(status().isConflict())
                .andExpect(header().exists("Retry-After"));

        admin.update("update payments.idempotency_keys set locked_until = now() - interval '1 second'"
                + " where merchant_id = ?", merchant);
        create("key-1", "5000", "XAF").andExpect(status().isCreated());
        balance("XAF", "5000");
    }

    @Test
    void simultaneousRequestsWithOneKeyCreateOnePayment() throws Exception {
        List<Callable<Integer>> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            requests.add(() -> create("same-key", "5000", "XAF").andReturn().getResponse().getStatus());
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Integer> answer : executor.invokeAll(requests)) {
                assertThat(answer.get()).isIn(201, 409);
            }
        }

        assertThat(count("select count(*) from payments.payments where merchant_id = ?", merchant)).isEqualTo(1);
        balance("XAF", "5000");
    }

    @Test
    void aDeclinedPaymentFailsAndMovesNoMoney() throws Exception {
        create("key-1", "5001", "XAF").andExpect(jsonPath("$.status").value("FAILED"));

        balance("XAF", "0");
    }

    @Test
    void noAnswerMeansUnknownUntilTheProviderIsAsked() throws Exception {
        String succeeded = id(create("key-1", "5002", "XAF")
                .andExpect(jsonPath("$.status").value("UNKNOWN")).andReturn());
        String declined = id(create("key-2", "5004", "XAF")
                .andExpect(jsonPath("$.status").value("UNKNOWN")).andReturn());
        balance("XAF", "0");

        refresh(succeeded).andExpect(jsonPath("$.status").value("CAPTURED"));
        refresh(succeeded).andExpect(jsonPath("$.status").value("CAPTURED"));
        refresh(declined).andExpect(jsonPath("$.status").value("FAILED"));

        balance("XAF", "5002");
    }

    @Test
    void theReconciliationJobSettlesOldPaymentsOnly() throws Exception {
        String id = id(create("key-1", "5003", "XAF")
                .andExpect(jsonPath("$.status").value("REQUIRES_ACTION")).andReturn());

        reconciliation.reconcileStale(Duration.ofMinutes(1));
        balance("XAF", "0"); // too recent to chase

        admin.update("update payments.payments set updated_at = now() - interval '5 minutes' where id = ?::uuid", id);
        assertThat(reconciliation.reconcileStale(Duration.ofMinutes(1))).isEqualTo(1);
        balance("XAF", "5003");
    }

    @Test
    void anotherMerchantCannotSeeAPayment() throws Exception {
        String id = id(create("key-1", "5000", "XAF").andReturn());

        http.perform(get("/v1/payments/" + id).header("Authorization", "Bearer " + merchants.register("Other shop").apiKey()))
                .andExpect(status().isNotFound());
        http.perform(get("/v1/payments/" + id).header("Authorization", bearer))
                .andExpect(status().isOk());
    }

    @Test
    void badRequestsAreRefused() throws Exception {
        create("k1", "10.5", "XAF").andExpect(status().isBadRequest()); // XAF has no decimals
        create("k2", "0", "XAF").andExpect(status().isBadRequest());
        create("k3", "-5", "XAF").andExpect(status().isBadRequest());
        create("k4", "1e9", "XAF").andExpect(status().isBadRequest());
        create("k5", "5000", "ETH").andExpect(status().isBadRequest());
        http.perform(post("/v1/payments").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()); // no Idempotency-Key
    }

    // ----- helpers -----

    private ResultActions create(String key, String amount, String currency) throws Exception {
        return http.perform(post("/v1/payments")
                .header("Authorization", bearer)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":\"%s\",\"currency\":\"%s\",\"payerReference\":\"customer-42\"}"
                        .formatted(amount, currency)));
    }

    private ResultActions refresh(String id) throws Exception {
        return http.perform(post("/v1/payments/" + id + "/refresh").header("Authorization", bearer));
    }

    private void balance(String currency, String expected) throws Exception {
        http.perform(get("/v1/balances/" + currency).header("Authorization", bearer))
                .andExpect(jsonPath("$.balance").value(expected));
    }

    private String id(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private long count(String sql, Object argument) {
        return admin.queryForObject(sql, Long.class, argument);
    }

    private static Path createWorkDirectory() {
        try {
            return Files.createTempDirectory("omnipay-payments");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
