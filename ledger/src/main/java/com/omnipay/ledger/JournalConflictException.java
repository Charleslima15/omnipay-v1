package com.omnipay.ledger;

import java.util.UUID;

/** A journal id was reused for different content. */
public class JournalConflictException extends LedgerException {

    public JournalConflictException(UUID journalId) {
        super("Journal " + journalId + " already exists with different content");
    }
}
