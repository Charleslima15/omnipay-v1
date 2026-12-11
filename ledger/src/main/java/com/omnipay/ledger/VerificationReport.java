package com.omnipay.ledger;

import java.util.List;

/**
 * The outcome of rechecking the ledger.
 *
 * @param problems              empty when everything is consistent
 * @param uncheckpointedEntries entries newer than the last checkpoint, not yet protected by one
 */
public record VerificationReport(
        List<String> problems, long entriesChecked, long checkpointsChecked, long uncheckpointedEntries) {

    public VerificationReport {
        problems = List.copyOf(problems);
    }

    public boolean clean() {
        return problems.isEmpty();
    }
}
