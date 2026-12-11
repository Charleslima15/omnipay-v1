package com.omnipay.app;

import com.omnipay.ledger.AccountPurpose;
import com.omnipay.ledger.AccountType;
import com.omnipay.ledger.EntryLine;
import com.omnipay.ledger.JournalDraft;
import com.omnipay.ledger.Ledger;
import com.omnipay.ledger.LedgerAccount;
import com.omnipay.ledger.UnknownAccountException;
import com.omnipay.payments.PaymentLedger;
import com.omnipay.shared.money.Currency;
import com.omnipay.shared.money.Money;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Connects the payments module to the ledger module. This is the only place that knows both. */
@Component
class LedgerBackedPaymentLedger implements PaymentLedger {

    private final Ledger ledger;

    LedgerBackedPaymentLedger(Ledger ledger) {
        this.ledger = ledger;
    }

    @Override
    public void recordCollection(UUID paymentId, UUID merchantId, Money amount) {
        LedgerAccount clearing = new LedgerAccount(idFor("provider-clearing", amount.currency().name()),
                AccountType.ASSET, AccountPurpose.PROVIDER_CLEARING, amount.currency(), false);
        LedgerAccount wallet = new LedgerAccount(walletId(merchantId, amount.currency()),
                AccountType.LIABILITY, AccountPurpose.WALLET, amount.currency(), false);
        ledger.openAccountIfAbsent(clearing);
        ledger.openAccountIfAbsent(wallet);

        // The provider now owes us the money, and we owe it to the merchant. The journal id comes from
        // the payment id, so recording the same payment twice moves money once.
        ledger.post(new JournalDraft(idFor("collection", paymentId.toString()),
                List.of(EntryLine.debit(clearing.id(), amount), EntryLine.credit(wallet.id(), amount)),
                null));
    }

    @Override
    public Money merchantBalance(UUID merchantId, Currency currency) {
        try {
            return ledger.balance(walletId(merchantId, currency));
        } catch (UnknownAccountException e) {
            return Money.zero(currency); // nothing collected yet
        }
    }

    private static UUID walletId(UUID merchantId, Currency currency) {
        return idFor("merchant-wallet", merchantId + ":" + currency);
    }

    /** The same inputs always give the same id. */
    private static UUID idFor(String kind, String value) {
        return UUID.nameUUIDFromBytes((kind + ":" + value).getBytes(StandardCharsets.UTF_8));
    }
}
