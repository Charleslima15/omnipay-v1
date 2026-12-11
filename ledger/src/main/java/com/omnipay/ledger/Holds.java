package com.omnipay.ledger;

import com.omnipay.shared.money.Money;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Reserving money for a payment that is still in progress: place a hold, then capture it when the
 * payment succeeds or release it when it fails. Every operation is safe to retry.
 */
public interface Holds {

    /**
     * Reserves part of an account's available balance.
     *
     * @param holdId chosen by the caller, so a retry does not reserve twice
     * @throws InsufficientFundsException if the available balance is too small
     * @throws HoldConflictException      if the id was used for a different account or amount
     */
    Hold place(UUID holdId, UUID accountId, Money amount, Duration timeToLive);

    /**
     * Posts the journal and closes the hold in one step. The journal may take less than was held (the
     * rest becomes available again) but never more.
     *
     * @throws HoldNotActiveException if the hold was released, expired or captured by another journal
     */
    List<LedgerEntry> capture(UUID holdId, JournalDraft journal);

    /**
     * Gives the money back. Releasing an already released or expired hold does nothing.
     *
     * @throws HoldNotActiveException if the hold was captured
     */
    Hold release(UUID holdId);

    /** Closes holds whose time has run out. Returns how many were closed. */
    int expireOverdue();

    Hold find(UUID holdId);

    /** Balance minus active holds: what can still be spent. */
    Money available(UUID accountId);
}
