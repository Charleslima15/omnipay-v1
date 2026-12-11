package com.omnipay.payments.internal;

import com.omnipay.payments.PaymentProvider;
import com.omnipay.payments.ProviderResult;
import com.omnipay.payments.ProviderResult.Outcome;
import com.omnipay.shared.money.Money;
import java.math.BigInteger;
import java.util.UUID;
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
