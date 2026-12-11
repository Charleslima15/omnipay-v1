package com.omnipay.payments.internal;

import com.omnipay.payments.Payment;
import com.omnipay.payments.PaymentStatus;
import com.omnipay.payments.WebhookEvent;
import com.omnipay.payments.WebhookProcessing;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Stores webhooks on arrival and acts on them afterwards. */
@Service
class WebhookInbox implements WebhookProcessing {

    private static final Logger log = LoggerFactory.getLogger(WebhookInbox.class);
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final int MAX_ATTEMPTS = 8;

    private record Due(long id, UUID paymentId, int attempts) {}

    private final JdbcTemplate jdbc;
    private final PaymentRepository payments;
    private final PaymentService service;

    WebhookInbox(JdbcTemplate jdbc, PaymentRepository payments, PaymentService service) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.service = service;
    }

    /** Keeps the message. A repeat of an event already stored changes nothing. */
    void store(String rail, WebhookEvent event, byte[] body) {
        OffsetDateTime now = payments.now();
        jdbc.update("insert into payments.webhook_inbox (rail, event_id, payment_id, body, received_at,"
                        + " next_attempt_at) values (?,?,?,?,?,?) on conflict (rail, event_id) do nothing",
                rail, event.eventId(), event.paymentId(), body, now, now);
    }

    @Override
    public int processDue() {
        int finished = 0;
        for (Due due : claim()) {
            finished += handle(due) ? 1 : 0;
        }
        return finished;
    }

    /**
     * Takes a batch for this worker. SKIP LOCKED lets several workers run without waiting for each
     * other, and pushing next_attempt_at forward is a lease: if this worker dies, the row comes back.
     */
    private List<Due> claim() {
        OffsetDateTime now = payments.now();
        return jdbc.query("update payments.webhook_inbox set attempts = attempts + 1, next_attempt_at = ?"
                        + " where id in (select id from payments.webhook_inbox where status = 'PENDING'"
                        + " and next_attempt_at <= ? order by next_attempt_at limit 50 for update skip locked)"
                        + " returning id, payment_id, attempts",
                (rs, row) -> new Due(rs.getLong("id"), rs.getObject("payment_id", UUID.class),
                        rs.getInt("attempts")),
                now.plus(LEASE), now);
    }

    private boolean handle(Due due) {
        try {
            if (settle(due.paymentId())) {
                jdbc.update("update payments.webhook_inbox set status = 'PROCESSED', processed_at = ? where id = ?",
                        payments.now(), due.id());
                return true;
            }
        } catch (RuntimeException e) {
            log.warn("Webhook {} could not be processed: {}", due.id(), e.toString());
        }
        retryLaterOrGiveUp(due);
        return false;
    }

    /** True once the payment has an answer. An early or unmatched message is parked for later. */
    private boolean settle(UUID paymentId) {
        Payment payment = payments.find(paymentId).orElse(null);
        if (payment == null || payment.status() == PaymentStatus.CREATED) {
            return false; // never let a webhook cause a charge
        }
        PaymentStatus status = service.refresh(paymentId, "WEBHOOK").status();
        return status != PaymentStatus.PROCESSING && status != PaymentStatus.UNKNOWN
                && status != PaymentStatus.REQUIRES_ACTION;
    }

    private void retryLaterOrGiveUp(Due due) {
        if (due.attempts() >= MAX_ATTEMPTS) {
            jdbc.update("update payments.webhook_inbox set status = 'DEAD' where id = ?", due.id());
            log.error("Webhook {} for payment {} given up after {} attempts", due.id(), due.paymentId(),
                    due.attempts());
            return;
        }
        // Exponential backoff with jitter, so many failures do not all retry in the same instant.
        long seconds = 1L << due.attempts();
        Duration wait = Duration.ofSeconds(seconds).plusMillis(ThreadLocalRandom.current().nextLong(1000));
        jdbc.update("update payments.webhook_inbox set next_attempt_at = ? where id = ?",
                payments.now().plus(wait), due.id());
    }
}
