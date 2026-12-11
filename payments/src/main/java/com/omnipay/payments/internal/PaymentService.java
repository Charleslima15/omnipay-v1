package com.omnipay.payments.internal;

import static com.omnipay.payments.PaymentStatus.AUTHORIZED;
import static com.omnipay.payments.PaymentStatus.CAPTURED;
import static com.omnipay.payments.PaymentStatus.CREATED;
import static com.omnipay.payments.PaymentStatus.FAILED;
import static com.omnipay.payments.PaymentStatus.PROCESSING;
import static com.omnipay.payments.PaymentStatus.REQUIRES_ACTION;
import static com.omnipay.payments.PaymentStatus.UNKNOWN;

import com.omnipay.payments.Payment;
import com.omnipay.payments.PaymentLedger;
import com.omnipay.payments.PaymentProvider;
import com.omnipay.payments.PaymentReconciliation;
import com.omnipay.payments.PaymentStateMachine;
import com.omnipay.payments.PaymentStatus;
import com.omnipay.payments.ProviderResult;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves payments through their states. The provider is always called OUTSIDE a database transaction:
 * a slow network call must not hold a connection and locks.
 */
@Service
class PaymentService implements PaymentReconciliation {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository payments;
    private final PaymentProvider provider;
    private final PaymentLedger ledger;
    private final TransactionTemplate transaction;

    PaymentService(PaymentRepository payments, PaymentProvider provider, PaymentLedger ledger,
                   PlatformTransactionManager transactionManager) {
        this.payments = payments;
        this.provider = provider;
        this.ledger = ledger;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    Payment get(UUID id) {
        return payments.find(id).orElseThrow(() -> new PaymentNotFoundException(id));
    }

    /** First attempt to collect a newly created payment. */
    Payment process(UUID id) {
        Payment created = get(id);
        if (created.status() != CREATED
                || !transaction.execute(s -> payments.move(created, PROCESSING, null, "API", null))) {
            return get(id); // someone else is already handling it
        }

        ProviderResult result;
        try {
            result = provider.charge(id, created.payerReference(), created.amount());
        } catch (RuntimeException e) {
            log.warn("No answer from provider for payment {}: {}", id, e.toString());
            result = new ProviderResult(ProviderResult.Outcome.PENDING, null, "no answer from provider");
        }
        return apply(id, result, "PROVIDER");
    }

    /** Asks the provider what happened and applies the answer. */
    Payment refresh(UUID id) {
        return refresh(id, "RECONCILIATION");
    }

    /** @param cause what prompted the question, recorded in the payment's history */
    Payment refresh(UUID id, String cause) {
        Payment payment = get(id);
        if (payment.status() == CREATED) {
            return process(id); // never sent to the provider
        }
        if (payment.status() != PROCESSING && payment.status() != UNKNOWN && payment.status() != REQUIRES_ACTION) {
            return payment;
        }
        return apply(id, provider.status(id, payment.amount()), cause);
    }

    @Override
    public int reconcileStale(Duration olderThan) {
        int changed = 0;
        for (UUID id : payments.openAndUntouchedSince(payments.now().minus(olderThan))) {
            try {
                PaymentStatus before = get(id).status();
                changed += refresh(id).status() == before ? 0 : 1;
            } catch (RuntimeException e) {
                log.warn("Could not reconcile payment {}: {}", id, e.toString()); // try again next run
            }
        }
        return changed;
    }

    /**
     * Applies a provider answer if it is a legal move from the current state. Status, history, outbox
     * and ledger posting commit together or not at all.
     */
    private Payment apply(UUID id, ProviderResult result, String cause) {
        transaction.executeWithoutResult(status -> {
            Payment current = get(id);
            List<PaymentStatus> path = switch (result.outcome()) {
                case SUCCEEDED -> List.of(AUTHORIZED, CAPTURED);
                case DECLINED -> List.of(FAILED);
                case ACTION_REQUIRED -> List.of(REQUIRES_ACTION);
                // No answer is never treated as failure.
                case PENDING, NOT_FOUND -> current.status() == PROCESSING ? List.of(UNKNOWN) : List.of();
            };
            if (path.isEmpty() || !PaymentStateMachine.canMove(current.status(), path.get(0))) {
                return;
            }
            for (PaymentStatus next : path) {
                if (!payments.move(current, next, result.reference(), cause, result.detail())) {
                    status.setRollbackOnly(); // changed under us: leave the other writer's result
                    return;
                }
                current = get(id);
            }
            if (current.status() == CAPTURED) {
                ledger.recordCollection(id, current.merchantId(), current.amount());
            }
        });
        return get(id);
    }
}
