package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnipay.identity.IssuedKey;
import com.omnipay.identity.Merchants;
import com.omnipay.payments.WebhookProcessing;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Plays the provider, and someone pretending to be the provider. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class WebhooksIT {

    private static final String SECRET = "test-webhook-secret";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Path WORK = createWorkDirectory();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        TestDatabase.connect(registry, POSTGRES);
        registry.add("omnipay.payments.simulated.webhook-secret", () -> SECRET);
        registry.add("omnipay.ledger.checkpoint.key-dir", () -> WORK.resolve("keys").toString());
        registry.add("omnipay.ledger.checkpoint.store-dir", () -> WORK.resolve("checkpoints").toString());
    }

    @Autowired
    MockMvc http;

    @Autowired
    ObjectMapper json;

    @Autowired
    WebhookProcessing webhooks;

    private final JdbcTemplate admin = TestDatabase.admin(POSTGRES);

    @Autowired
    Merchants merchants;

    private UUID merchant;
    private String bearer;

    @BeforeEach
    void emptyInbox() {
        IssuedKey key = merchants.register("Test shop");
        merchant = key.merchantId();
        bearer = "Bearer " + key.apiKey();
        admin.update("delete from payments.webhook_inbox");
    }

    @Test
    void aGenuineWebhookIsAcknowledgedFirstAndAppliedAfterwards() throws Exception {
        UUID payment = pay("5003"); // waiting for the payer to approve

        assertThat(send(body("evt-1", payment))).isEqualTo(200);
        assertStatus(payment, "REQUIRES_ACTION"); // nothing happens during the request itself

        assertThat(webhooks.processDue()).isEqualTo(1);
        assertStatus(payment, "CAPTURED");
        assertBalance("5003");
        http.perform(get("/v1/payments/" + payment + "/events").header("Authorization", bearer))
                .andExpect(jsonPath("$[-1:].cause").value("WEBHOOK"));
    }

    @Test
    void forgedAlteredAndUnsignedMessagesAreRejected() throws Exception {
        UUID payment = pay("5003");
        String body = body("evt-1", payment);
        long now = Instant.now().getEpochSecond();

        assertThat(deliver(body, now, sign("wrong-secret", now, body))).isEqualTo(401);
        assertThat(deliver(body.replace("evt-1", "evt-2"), now, sign(SECRET, now, body))).isEqualTo(401);
        assertThat(deliver(body, now + 1, sign(SECRET, now, body))).isEqualTo(401); // timestamp changed
        assertThat(deliver(body, now, "not-hex")).isEqualTo(401);
        assertThat(http.perform(post("/v1/webhooks/simulated").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn().getResponse().getStatus()).isEqualTo(401);

        assertThat(stored()).isZero();
    }

    @Test
    void oldOrFutureTimestampsAreRejectedEvenWhenCorrectlySigned() throws Exception {
        String body = body("evt-1", pay("5003"));
        for (long offset : new long[] {-600, 600}) {
            long time = Instant.now().getEpochSecond() + offset;
            assertThat(deliver(body, time, sign(SECRET, time, body))).isEqualTo(401);
        }
        assertThat(stored()).isZero();
    }

    @Test
    void theSameEventDeliveredTwiceIsHandledOnce() throws Exception {
        UUID payment = pay("5003");

        assertThat(send(body("evt-1", payment))).isEqualTo(200);
        assertThat(send(body("evt-1", payment))).isEqualTo(200);
        assertThat(stored()).isEqualTo(1);

        assertThat(webhooks.processDue()).isEqualTo(1);
        assertThat(webhooks.processDue()).isZero();
        assertBalance("5003");
    }

    @Test
    void whatTheMessageClaimsIsNotBelieved() throws Exception {
        UUID payment = pay("5004"); // the provider's status API will say: declined

        send("{\"eventId\":\"evt-1\",\"paymentId\":\"%s\",\"status\":\"succeeded\"}".formatted(payment));
        webhooks.processDue();

        assertStatus(payment, "FAILED");
        assertBalance("0");
    }

    @Test
    void aMessageForAnUnknownPaymentIsParkedAndFinallyGivenUp() throws Exception {
        send(body("evt-1", UUID.randomUUID()));

        assertThat(webhooks.processDue()).isZero();
        assertThat(inbox("status")).isEqualTo("PENDING");
        assertThat(webhooks.processDue()).isZero(); // not due again yet
        assertThat(inbox("attempts")).isEqualTo("1");

        admin.update("update payments.webhook_inbox set attempts = 7, next_attempt_at = now()");
        webhooks.processDue();
        assertThat(inbox("status")).isEqualTo("DEAD");
    }

    @Test
    void severalWorkersShareTheWorkWithoutDoingAnyTwice() throws Exception {
        for (int i = 0; i < 20; i++) {
            send(body("evt-" + i, pay("5003")));
        }
        List<Callable<Integer>> workers = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            workers.add(webhooks::processDue);
        }

        int finished = 0;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Integer> result : executor.invokeAll(workers)) {
                finished += result.get();
            }
        }

        assertThat(finished).isEqualTo(20);
        assertBalance(String.valueOf(20 * 5003));
    }

    @Test
    void unreadableMessagesAndUnknownRailsAreRefused() throws Exception {
        assertThat(send("not json")).isEqualTo(400);
        assertThat(send("{\"eventId\":\"evt-1\"}")).isEqualTo(400);
        assertThat(http.perform(post("/v1/webhooks/nobody").contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(stored()).isZero();
    }

    // ----- helpers -----

    private UUID pay(String amount) throws Exception {
        String response = http.perform(post("/v1/payments")
                        .header("Authorization", bearer)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":\"%s\",\"currency\":\"XAF\",\"payerReference\":\"c-1\"}"
                                .formatted(amount)))
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(response).get("id").asText());
    }

    private static String body(String eventId, UUID payment) {
        return "{\"eventId\":\"%s\",\"paymentId\":\"%s\"}".formatted(eventId, payment);
    }

    private int send(String body) throws Exception {
        long now = Instant.now().getEpochSecond();
        return deliver(body, now, sign(SECRET, now, body));
    }

    private int deliver(String body, long timestamp, String signature) throws Exception {
        return http.perform(post("/v1/webhooks/simulated")
                        .header("Webhook-Timestamp", timestamp)
                        .header("Webhook-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse().getStatus();
    }

    private static String sign(String secret, long timestamp, String body) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
    }

    private void assertStatus(UUID payment, String expected) throws Exception {
        http.perform(get("/v1/payments/" + payment).header("Authorization", bearer))
                .andExpect(jsonPath("$.status").value(expected));
    }

    private void assertBalance(String expected) throws Exception {
        http.perform(get("/v1/balances/XAF").header("Authorization", bearer))
                .andExpect(jsonPath("$.balance").value(expected));
    }

    private long stored() {
        return admin.queryForObject("select count(*) from payments.webhook_inbox", Long.class);
    }

    private String inbox(String column) {
        return admin.queryForObject("select " + column + "::text from payments.webhook_inbox", String.class);
    }

    private static Path createWorkDirectory() {
        try {
            return Files.createTempDirectory("omnipay-webhooks");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
