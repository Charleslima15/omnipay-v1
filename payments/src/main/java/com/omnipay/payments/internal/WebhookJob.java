package com.omnipay.payments.internal;

import com.omnipay.payments.WebhookProcessing;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Acts on stored webhooks every couple of seconds. */
@Component
class WebhookJob {

    private final WebhookProcessing webhooks;

    WebhookJob(WebhookProcessing webhooks) {
        this.webhooks = webhooks;
    }

    @Scheduled(
            initialDelayString = "${omnipay.payments.webhook-interval:PT2S}",
            fixedDelayString = "${omnipay.payments.webhook-interval:PT2S}")
    void run() {
        webhooks.processDue();
    }
}
