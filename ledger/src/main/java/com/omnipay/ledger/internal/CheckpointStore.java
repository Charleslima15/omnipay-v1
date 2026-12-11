package com.omnipay.ledger.internal;

import com.omnipay.ledger.Checkpoint;
import java.util.Map;

/**
 * The copy of each checkpoint kept away from the database. Production will use object storage with a
 * retention lock, so that not even an administrator can change or delete a copy.
 */
interface CheckpointStore {

    /** Writes a new copy and returns where it went. Must refuse to overwrite. */
    String write(Checkpoint checkpoint);

    /** Every stored copy, by checkpoint number. */
    Map<Long, Checkpoint> readAll();
}
