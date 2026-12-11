package com.omnipay.payments.internal;

import com.omnipay.payments.Payment;
import com.omnipay.payments.PaymentStatus;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for payments. Callers provide the transaction. */
@Repository
class PaymentRepository {

    record Event(String from, String to, String cause, String detail, String occurredAt) {}

    private final JdbcTemplate jdbc;
    private final Clock clock = Clock.systemUTC();

    PaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void insert(UUID id, UUID merchantId, String payerReference, Money amount, String rail) {
        OffsetDateTime now = now();
        jdbc.update("insert into payments.payments (id, merchant_id, payer_reference, amount_minor, currency,"
                        + " status, rail, created_at, updated_at) values (?,?,?,?,?,'CREATED',?,?,?)",
                id, merchantId, payerReference, new BigDecimal(amount.amountMinor()), amount.currency().name(),
                rail, now, now);
        record(id, null, PaymentStatus.CREATED, "API", null);
    }

    Optional<Payment> find(UUID id) {
        return jdbc.query("select * from payments.payments where id = ?", (rs, row) -> toPayment(rs), id)
                .stream().findFirst();
    }

    /**
     * Changes status only if nobody else has changed the payment since it was read (optimistic locking).
     * The history row and the outgoing event are written with it.
     */
    boolean move(Payment from, PaymentStatus to, String providerReference, String cause, String detail) {
        int changed = jdbc.update("update payments.payments set status = ?,"
                        + " provider_reference = coalesce(?, provider_reference), version = version + 1,"
                        + " updated_at = ? where id = ? and version = ?",
                to.name(), providerReference, now(), from.id(), from.version());
        if (changed == 1) {
            record(from.id(), from.status(), to, cause, detail);
        }
        return changed == 1;
    }

    List<Event> events(UUID paymentId) {
        return jdbc.query("select * from payments.payment_events where payment_id = ? order by id",
                (rs, row) -> new Event(rs.getString("from_status"), rs.getString("to_status"),
                        rs.getString("cause"), rs.getString("detail"),
                        rs.getObject("occurred_at", OffsetDateTime.class).toInstant().toString()),
                paymentId);
    }

    List<UUID> openAndUntouchedSince(OffsetDateTime cutoff) {
        return jdbc.query("select id from payments.payments where status in"
                        + " ('CREATED', 'REQUIRES_ACTION', 'PROCESSING', 'UNKNOWN') and updated_at <= ?"
                        + " order by updated_at limit 100",
                (rs, row) -> rs.getObject("id", UUID.class), cutoff);
    }

    OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private void record(UUID paymentId, PaymentStatus from, PaymentStatus to, String cause, String detail) {
        jdbc.update("insert into payments.payment_events (payment_id, from_status, to_status, cause, detail,"
                        + " occurred_at) values (?,?,?,?,?,?)",
                paymentId, from == null ? null : from.name(), to.name(), cause, detail, now());
        jdbc.update("insert into payments.outbox (aggregate_id, event_type, payload, created_at)"
                        + " values (?, ?, jsonb_build_object('paymentId', ?::text, 'status', ?::text), ?)",
                paymentId, "payment." + to.name().toLowerCase(java.util.Locale.ROOT), paymentId.toString(),
                to.name(), now());
    }

    private static Payment toPayment(ResultSet rs) throws SQLException {
        return new Payment(
                rs.getObject("id", UUID.class),
                rs.getObject("merchant_id", UUID.class),
                rs.getString("payer_reference"),
                new Money(rs.getBigDecimal("amount_minor").toBigIntegerExact(),
                        Currency.valueOf(rs.getString("currency"))),
                PaymentStatus.valueOf(rs.getString("status")),
                rs.getString("rail"),
                rs.getString("provider_reference"),
                rs.getLong("version"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
