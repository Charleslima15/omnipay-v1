package com.omnipay.payments.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnipay.payments.PaymentProvider;
import com.omnipay.payments.ProviderResult;
import com.omnipay.payments.ProviderResult.Outcome;
import com.omnipay.payments.WebhookEvent;
import com.omnipay.payments.WebhookRejectedException;
import com.omnipay.payments.WebhookRejectedException.Reason;
import com.omnipay.shared.money.Money;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * SIMULATED: stands in for a real provider. No money moves anywhere. The last two digits of the
 * amount in minor units choose what happens, so every path can be tried on purpose:
 *
 * <pre>
 *   01  declined
 *   02  no answer, and a later status check says it succeeded
 *   03  payer must approve, and a later status check says they did
 *   04  no answer, and a later status check says it was declined
 *   any other value succeeds at once
 * </pre>
 */
@Component
class SimulatedProvider implements PaymentProvider {

    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    private final byte[] secret;
    private final ObjectMapper json;
    private final Clock clock = Clock.systemUTC();

    SimulatedProvider(@Value("${omnipay.payments.simulated.webhook-secret}") String secret, ObjectMapper json) {
        if (secret.isBlank()) {
            throw new IllegalStateException("A webhook secret is required");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.json = json;
    }

    /**
     * Webhook-Signature is HMAC-SHA256, in hex, of "timestamp.body". Signing the timestamp too means an
     * old message cannot be given a fresh time.
     */
    @Override
    public WebhookEvent readWebhook(byte[] body, Function<String, String> header) {
        String timestamp = header.apply("Webhook-Timestamp");
        String signature = header.apply("Webhook-Signature");
        if (timestamp == null || signature == null || !signatureMatches(timestamp, body, signature)) {
            throw rejected(Reason.NOT_AUTHENTIC, "Bad or missing signature");
        }
        requireRecent(timestamp);

        try {
            JsonNode node = json.readTree(body);
            String eventId = node.path("eventId").asText("");
            if (eventId.isBlank() || eventId.length() > 200) {
                throw rejected(Reason.MALFORMED, "eventId is required");
            }
            return new WebhookEvent(eventId, UUID.fromString(node.path("paymentId").asText("")));
        } catch (IOException | IllegalArgumentException e) {
            throw rejected(Reason.MALFORMED, "Body must be JSON with eventId and paymentId");
        }
    }

    private boolean signatureMatches(String timestamp, byte[] body, String signature) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            byte[] expected = mac.doFinal(body);
            // Constant time: how long the comparison takes reveals nothing about how close a guess was.
            return MessageDigest.isEqual(expected, HexFormat.of().parseHex(signature));
        } catch (IllegalArgumentException e) {
            return false; // not hex
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private void requireRecent(String timestamp) {
        try {
            Instant sent = Instant.ofEpochSecond(Long.parseLong(timestamp));
            if (Duration.between(sent, clock.instant()).abs().compareTo(TOLERANCE) > 0) {
                throw rejected(Reason.NOT_AUTHENTIC, "Timestamp is outside the allowed window");
            }
        } catch (NumberFormatException | DateTimeException | ArithmeticException e) {
            throw rejected(Reason.NOT_AUTHENTIC, "Bad timestamp");
        }
    }

    private static WebhookRejectedException rejected(Reason reason, String message) {
        return new WebhookRejectedException(reason, message);
    }

    @Override
    public String rail() {
        return "SIMULATED";
    }

    @Override
    public ProviderResult charge(UUID paymentId, String payerReference, Money amount) {
        return switch (code(amount)) {
            case 1 -> result(Outcome.DECLINED, paymentId, "insufficient funds at provider");
            case 2, 4 -> throw new IllegalStateException("simulated timeout");
            case 3 -> result(Outcome.ACTION_REQUIRED, paymentId, "waiting for payer approval");
            default -> result(Outcome.SUCCEEDED, paymentId, null);
        };
    }

    @Override
    public ProviderResult status(UUID paymentId, Money amount) {
        return switch (code(amount)) {
            case 1, 4 -> result(Outcome.DECLINED, paymentId, "declined");
            default -> result(Outcome.SUCCEEDED, paymentId, null);
        };
    }

    private static int code(Money amount) {
        return amount.amountMinor().mod(BigInteger.valueOf(100)).intValue();
    }

    private static ProviderResult result(Outcome outcome, UUID paymentId, String detail) {
        return new ProviderResult(outcome, "sim_" + paymentId, detail);
    }
}
