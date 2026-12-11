package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnipay.identity.IssuedKey;
import com.omnipay.identity.Merchants;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Who gets in, and who does not. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AuthenticationIT {

    private static final String ADMIN = "Bearer test-admin-token-0123456789";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Path WORK = createWorkDirectory();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        TestDatabase.connect(registry, POSTGRES);
        registry.add("omnipay.admin.token", () -> ADMIN.substring("Bearer ".length()));
        registry.add("omnipay.ledger.checkpoint.key-dir", () -> WORK.resolve("keys").toString());
        registry.add("omnipay.ledger.checkpoint.store-dir", () -> WORK.resolve("checkpoints").toString());
    }

    @Autowired
    MockMvc http;

    @Autowired
    ObjectMapper json;

    @Autowired
    Merchants merchants;

    private final JdbcTemplate admin = TestDatabase.admin(POSTGRES);

    @Test
    void missingWrongAndMalformedKeysGetTheSameAnswer() throws Exception {
        IssuedKey real = merchants.register("Shop");
        String wrongSecret = "opk_" + real.keyId() + "_" + "0".repeat(64);

        String expected = http.perform(get("/v1/balances/XAF")).andReturn().getResponse().getContentAsString();
        for (String header : List.of("Bearer " + wrongSecret, "Bearer nonsense", "Basic abc", "Bearer ")) {
            var response = http.perform(get("/v1/balances/XAF").header("Authorization", header))
                    .andReturn().getResponse();
            assertThat(response.getStatus()).as(header).isEqualTo(401);
            assertThat(response.getContentAsString()).as(header).isEqualTo(expected);
        }
    }

    @Test
    void theMerchantComesFromTheKeyAndNothingElse() throws Exception {
        IssuedKey shop = merchants.register("Shop");
        IssuedKey other = merchants.register("Other");
        String paymentId = json.readTree(http.perform(pay("Bearer " + shop.apiKey()))
                .andReturn().getResponse().getContentAsString()).get("id").asText();

        // Claiming to be the first shop in a header changes nothing.
        assertThat(statusOf(get("/v1/payments/" + paymentId)
                .header("Authorization", "Bearer " + other.apiKey())
                .header("Merchant-Id", shop.merchantId()))).isEqualTo(404);
        assertThat(statusOf(get("/v1/payments/" + paymentId)
                .header("Authorization", "Bearer " + shop.apiKey()))).isEqualTo(200);
    }

    @Test
    void aRevokedKeyStopsAtOnceWhileTheReplacementWorks() throws Exception {
        IssuedKey old = merchants.register("Shop");
        IssuedKey replacement = merchants.issueKey(old.merchantId());

        assertThat(statusOf(delete("/v1/admin/keys/" + old.keyId()).header("Authorization", ADMIN))).isEqualTo(204);

        assertThat(statusOf(balance("Bearer " + old.apiKey()))).isEqualTo(401);
        assertThat(statusOf(balance("Bearer " + replacement.apiKey()))).isEqualTo(200);
        assertThat(statusOf(delete("/v1/admin/keys/" + old.keyId()).header("Authorization", ADMIN))).isEqualTo(404);
    }

    @Test
    void onlyAHashOfTheSecretIsStored() {
        IssuedKey key = merchants.register("Shop");
        String secret = key.apiKey().substring(key.apiKey().lastIndexOf('_') + 1);

        String row = admin.queryForObject("select row_to_json(k)::text from identity.api_keys k where key_id = ?",
                String.class, key.keyId());

        assertThat(row).doesNotContain(secret);
        assertThat(key.toString()).doesNotContain(secret);
    }

    @Test
    void adminAndMerchantDoorsDoNotOpenForEachOther() throws Exception {
        MockHttpServletRequestBuilder register = post("/v1/admin/merchants")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"New shop\"}");
        assertThat(statusOf(register)).isEqualTo(401);
        assertThat(statusOf(register.header("Authorization", "Bearer " + merchants.register("Shop").apiKey())))
                .isEqualTo(403);
        assertThat(statusOf(balance(ADMIN))).isEqualTo(403);

        var created = http.perform(post("/v1/admin/merchants").header("Authorization", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"New shop\"}"))
                .andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        JsonNode body = json.readTree(created.getContentAsString());
        assertThat(statusOf(balance("Bearer " + body.get("apiKey").asText()))).isEqualTo(200);
        assertThat(statusOf(post("/v1/admin/merchants/" + UUID.randomUUID() + "/keys")
                .header("Authorization", ADMIN))).isEqualTo(404);
    }

    @Test
    void healthNeedsNoKeyAndUnlistedPathsAreRefused() throws Exception {
        assertThat(statusOf(get("/actuator/health"))).isEqualTo(200);
        assertThat(statusOf(get("/something-else"))).isEqualTo(401);
        assertThat(statusOf(get("/actuator/env").header("Authorization", ADMIN))).isEqualTo(403);
    }

    private int statusOf(MockHttpServletRequestBuilder request) throws Exception {
        return http.perform(request).andReturn().getResponse().getStatus();
    }

    private static MockHttpServletRequestBuilder balance(String authorization) {
        return get("/v1/balances/XAF").header("Authorization", authorization);
    }

    private static MockHttpServletRequestBuilder pay(String authorization) {
        return post("/v1/payments")
                .header("Authorization", authorization)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":\"5000\",\"currency\":\"XAF\",\"payerReference\":\"c-1\"}");
    }

    private static Path createWorkDirectory() {
        try {
            return Files.createTempDirectory("omnipay-auth");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
