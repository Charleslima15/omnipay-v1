package com.omnipay.payments.internal;

import java.util.UUID;

class PaymentNotFoundException extends RuntimeException {

    PaymentNotFoundException(UUID id) {
        super("No payment " + id);
    }
}
