package com.omnipay.payments.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnipay.payments.Payment;
import com.omnipay.payments.PaymentLedger;
import com.omnipay.payments.PaymentProvider;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The payments web API.
 *
 * <p>The caller has already been authenticated by the application. The principal's name is the merchant
 * id, worked out from the API key and never taken from anything the caller can type.
 */
@RestController
@RequestMapping("/v1")
class PaymentController {

    record CreateRequest(String amount, String currency, String payerReference) {}

    record PaymentView(UUID id, String status, String amount, String currency, String payerReference,
                       String createdAt) {

        static PaymentView of(Payment p) {
            return new PaymentView(p.id(), p.status().name(), p.amount().toDecimalString(),
                    p.amount().currency().name(), p.payerReference(), p.createdAt().toString());
        }
    }

    record BalanceView(String currency, String balance) {}

    // Bounded on purpose: a huge or exponent-style number must not reach BigDecimal.
    private static final Pattern AMOUNT = Pattern.compile("[0-9]{1,18}([.][0-9]{1,18})?");

    private final PaymentService service;
    private final IdempotencyStore idempotency;
    private final PaymentRepository payments;
    private final PaymentProvider provider;
    private final PaymentLedger ledger;
    private final ObjectMapper json;

    PaymentController(PaymentService service, IdempotencyStore idempotency, PaymentRepository payments,
                      PaymentProvider provider, PaymentLedger ledger, ObjectMapper json) {
        this.service = service;
        this.idempotency = idempotency;
        this.payments = payments;
        this.provider = provider;
        this.ledger = ledger;
        this.json = json;
    }

    @PostMapping("/payments")
    public ResponseEntity<String> create(
            Principal caller,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody CreateRequest request) {
        UUID merchantId = UUID.fromString(caller.getName());

        if (key.isBlank() || key.length() > 255) {
            throw problem(HttpStatus.BAD_REQUEST, "Idempotency-Key must be 1 to 255 characters");
        }
        Money amount = parseAmount(request);
        String payer = request.payerReference();
        if (payer == null || payer.isBlank() || payer.length() > 100) {
            throw problem(HttpStatus.BAD_REQUEST, "payerReference must be 1 to 100 characters");
        }

        String hash = IdempotencyStore.fingerprint("POST", "/v1/payments",
                amount.amountMinor().toString(), amount.currency().name(), payer);
        IdempotencyStore.Claim claim = idempotency.claim(merchantId, key, hash,
                id -> payments.insert(id, merchantId, payer, amount, provider.rail()));

        return switch (claim) {
            case IdempotencyStore.Claim.Fresh fresh -> finish(merchantId, key, service.process(fresh.paymentId()));
            case IdempotencyStore.Claim.Abandoned old -> finish(merchantId, key, service.get(old.paymentId()));
            case IdempotencyStore.Claim.Replay replay -> respond(replay.status(), replay.body())
                    .header("Idempotent-Replayed", "true").body(replay.body());
            case IdempotencyStore.Claim.Mismatch ignored -> throw problem(HttpStatus.UNPROCESSABLE_ENTITY,
                    "This Idempotency-Key was already used for a different request");
            case IdempotencyStore.Claim.Busy ignored -> throw busy();
        };
    }

    @GetMapping("/payments/{id}")
    public PaymentView get(Principal caller, @PathVariable("id") UUID id) {
        UUID merchantId = UUID.fromString(caller.getName());
        return PaymentView.of(owned(merchantId, id));
    }

    @GetMapping("/payments/{id}/events")
    public List<PaymentRepository.Event> events(Principal caller,
                                                @PathVariable("id") UUID id) {
        UUID merchantId = UUID.fromString(caller.getName());
        owned(merchantId, id);
        return payments.events(id);
    }

    /** Ask the provider for news now, instead of waiting for the reconciliation job. */
    @PostMapping("/payments/{id}/refresh")
    public PaymentView refresh(Principal caller, @PathVariable("id") UUID id) {
        UUID merchantId = UUID.fromString(caller.getName());
        owned(merchantId, id);
        return PaymentView.of(service.refresh(id));
    }

    @GetMapping("/balances/{currency}")
    public BalanceView balance(Principal caller,
                               @PathVariable("currency") String currency) {
        UUID merchantId = UUID.fromString(caller.getName());
        Currency parsed = parseCurrency(currency);
        return new BalanceView(parsed.name(), ledger.merchantBalance(merchantId, parsed).toDecimalString());
    }

    /** Another merchant's payment looks exactly like a missing one, so ids cannot be probed. */
    private Payment owned(UUID merchantId, UUID id) {
        Payment payment = service.get(id);
        if (!payment.merchantId().equals(merchantId)) {
            throw new PaymentNotFoundException(id);
        }
        return payment;
    }

    private ResponseEntity<String> finish(UUID merchantId, String key, Payment payment) {
        try {
            String body = json.writeValueAsString(PaymentView.of(payment));
            idempotency.complete(merchantId, key, HttpStatus.CREATED.value(), body);
            return respond(HttpStatus.CREATED.value(), body)
                    .location(URI.create("/v1/payments/" + payment.id())).body(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseEntity.BodyBuilder respond(int status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON);
    }

    private static Money parseAmount(CreateRequest request) {
        Currency currency = parseCurrency(request.currency());
        if (request.amount() == null || !AMOUNT.matcher(request.amount()).matches()) {
            throw problem(HttpStatus.BAD_REQUEST, "amount must be a plain decimal string such as \"150.00\"");
        }
        try {
            Money amount = Money.parse(request.amount(), currency);
            if (!amount.isPositive()) {
                throw problem(HttpStatus.BAD_REQUEST, "amount must be greater than zero");
            }
            return amount;
        } catch (IllegalArgumentException e) {
            throw problem(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private static Currency parseCurrency(String code) {
        for (Currency currency : Currency.values()) {
            if (currency.name().equals(code) && currency.kind() == Currency.Kind.FIAT) {
                return currency;
            }
        }
        throw problem(HttpStatus.BAD_REQUEST, "Unsupported currency");
    }

    private static ErrorResponseException problem(HttpStatus status, String detail) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detail), null);
    }

    private static ErrorResponseException busy() {
        ErrorResponseException error = problem(HttpStatus.CONFLICT, "This request is already being processed");
        error.getHeaders().set(HttpHeaders.RETRY_AFTER, "2");
        return error;
    }
}
