package com.omnipay.payments.internal;

import com.omnipay.payments.PaymentProvider;
import com.omnipay.payments.WebhookEvent;
import com.omnipay.payments.WebhookRejectedException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where providers send news. Anyone on the internet can call such an address, so nothing is believed
 * until the signature is checked. The reply is quick; the work happens later.
 */
@RestController
class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);
    private static final int MAX_BYTES = 64 * 1024;

    private final PaymentProvider provider;
    private final WebhookInbox inbox;

    WebhookController(PaymentProvider provider, WebhookInbox inbox) {
        this.provider = provider;
        this.inbox = inbox;
    }

    @PostMapping("/v1/webhooks/{rail}")
    public ResponseEntity<Void> receive(@PathVariable("rail") String rail,
                                        @RequestHeader Map<String, String> headers,
                                        @RequestBody byte[] body) {
        if (!provider.rail().equalsIgnoreCase(rail)) {
            return ResponseEntity.notFound().build();
        }
        if (body.length > MAX_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        try {
            WebhookEvent event = provider.readWebhook(body, name -> header(headers, name));
            inbox.store(provider.rail(), event, body);
            return ResponseEntity.ok().build();
        } catch (WebhookRejectedException e) {
            log.warn("Rejected a webhook on rail {}: {}", provider.rail(), e.getMessage());
            HttpStatus status = e.reason() == WebhookRejectedException.Reason.NOT_AUTHENTIC
                    ? HttpStatus.UNAUTHORIZED
                    : HttpStatus.BAD_REQUEST;
            return ResponseEntity.status(status).build();
        }
    }

    /** Header names are not case sensitive. */
    private static String header(Map<String, String> headers, String name) {
        return headers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }
}
