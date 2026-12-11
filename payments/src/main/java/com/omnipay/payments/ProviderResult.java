package com.omnipay.payments;

/** The provider's answer, translated into our own terms. */
public record ProviderResult(Outcome outcome, String reference, String detail) {

    public enum Outcome {
        SUCCEEDED,
        DECLINED,
        /** The payer must approve, for example by entering a PIN on their phone. */
        ACTION_REQUIRED,
        PENDING,
        NOT_FOUND
    }
}
