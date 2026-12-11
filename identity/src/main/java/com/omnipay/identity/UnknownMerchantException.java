package com.omnipay.identity;

import java.util.UUID;

public class UnknownMerchantException extends RuntimeException {

    public UnknownMerchantException(UUID merchantId) {
        super("No merchant " + merchantId);
    }
}
