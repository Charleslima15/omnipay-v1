package com.omnipay.ledger;

import com.omnipay.shared.money.Money;
import java.util.List;
import java.util.UUID;

/** The public face of the ledger module. Everything that moves money goes through {@link #post}. */
public interface Ledger {

    void openAccount(LedgerAccount account);

    /** Like {@link #openAccount}, but does nothing if an account with this id already exists. */
    void openAccountIfAbsent(LedgerAccount account);

    /**
     * Posts a journal atomically: either every line is recorded or none is.
     *
     * <p>Safe to retry. Posting the same journal again returns the entries already recorded and moves
     * no money.
     *
     * @throws InsufficientFundsException if an account that may not go negative would do so
     * @throws UnknownAccountException    if a line names an account that does not exist
     * @throws JournalConflictException   if the journal id was already used for different content
     * @throws LedgerException            for a currency mismatch or a second reversal
     */
    List<LedgerEntry> post(JournalDraft journal);

    /** The balance in the account's normal direction (positive means the account holds value). */
    Money balance(UUID accountId);

    /** Every entry of an account, oldest first. */
    List<LedgerEntry> entries(UUID accountId);
}
