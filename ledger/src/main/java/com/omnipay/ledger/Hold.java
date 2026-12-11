package com.omnipay.ledger;

import com.omnipay.shared.money.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * Money set aside on an account. It has not moved, but it can no longer be spent by anything else.
 *
 * @param captureJournalId the journal that took the money, only when CAPTURED
 */
public record Hold(
        UUID id,
        UUID accountId,
        Money amount,
        HoldStatus status,
        Instant expiresAt,
        UUID captureJournalId) {
}
