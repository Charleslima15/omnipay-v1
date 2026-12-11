package com.omnipay.payments;

import com.omnipay.shared.money.Money;
import java.util.UUID;

/**
 * What payments needs from the books. The application implements this with the ledger module, so
 * the two modules never depend on each other.
 */
public interface PaymentLedger {

    /** Records money collected for a merchant. Safe to call again for the same payment. */
    void recordCollection(UUID paymentId, UUID merchantId, Money amount);

    Money merchantBalance(UUID merchantId, com.omnipay.shared.money.Currency currency);
}
