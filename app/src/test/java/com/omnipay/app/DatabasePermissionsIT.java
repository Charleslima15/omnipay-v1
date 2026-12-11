package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** What the running application is NOT allowed to do, even if its code (or an attacker in it) tries. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DatabasePermissionsIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.connect(registry, POSTGRES);
    }

    @Autowired
    JdbcTemplate jdbc; // the application's own connection

    @Test
    void theApplicationConnectsAsTheLimitedUser() {
        assertThat(jdbc.queryForObject("select current_user", String.class)).isEqualTo("omnipay_app");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "update ledger.entries set amount_minor = 1",
            "delete from ledger.entries",
            "truncate ledger.entries",
            "delete from ledger.journals",
            "delete from ledger.checkpoints",
            "delete from ledger.holds",
            "delete from identity.api_keys",
            "update identity.api_keys set secret_hash = null",
            "delete from payments.payment_events",
            "delete from payments.webhook_inbox",
            "update payments.webhook_inbox set body = null",
            "update ledger.holds set amount_minor = 1",
            "update ledger.accounts set allow_negative = true",
            "update ledger.account_balances set allow_negative = true",
            "delete from ledger.account_balances",
            "insert into ledger.currencies (code, scale, kind) values ('FAKE', 2, 'FIAT')",
            "alter table ledger.entries disable trigger user",
            "drop table ledger.entries",
            "create table ledger.shadow (id int)"
    })
    void isRefused(String forbidden) {
        assertThatThrownBy(() -> jdbc.execute(forbidden))
                .rootCause()
                .hasMessageMatching("(?s).*(permission denied|must be owner).*");
    }
}
