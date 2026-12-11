package com.omnipay.payments;

/** A webhook that must not be accepted. */
public class WebhookRejectedException extends RuntimeException {

    public enum Reason {
        /** The signature or timestamp does not prove it came from the provider, just now. */
        NOT_AUTHENTIC,
        /** Genuine, but we cannot read it. */
        MALFORMED
    }

    private final Reason reason;

    public WebhookRejectedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
