package com.omnipay.payments;

/** Works through webhooks that have been received but not yet acted on. */
public interface WebhookProcessing {

    /** @return how many webhooks were finished */
    int processDue();
}
