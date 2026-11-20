package com.percyvalmasuku.txagg.ingestion.application;

import java.util.Optional;

/**
 * How one unit of work ended.
 *
 * @param stored transactions inserted by this unit
 * @param duplicates valid records that were already stored
 * @param rejected records that could not be normalised and were skipped
 * @param pages pages committed
 * @param lastOutboxId the highest id of the outbox rows the unit's committed pages wrote; 0 when
 *     they wrote none
 * @param failure what failed a {@link Status#FAILED} unit; null otherwise
 */
public record UnitOutcome(
        Status status, int stored, int duplicates, int rejected, int pages, long lastOutboxId,
        RuntimeException failure) {

    public enum Status {
        /** Read to the end of the source; every fetched page is committed. */
        SUCCEEDED,
        /** A fetch or a store failed; the cursor stays after the last committed page. */
        FAILED,
        /** Another unit holds the cursor's lease; nothing ran. */
        NOT_CLAIMED
    }

    /** An outcome with no outbox row and no failure cause. */
    public UnitOutcome(Status status, int stored, int duplicates, int rejected, int pages) {
        this(status, stored, duplicates, rejected, pages, 0, null);
    }

    /** What failed the unit; empty unless it {@link Status#FAILED} with a known cause. */
    public Optional<RuntimeException> failureCause() {
        return Optional.ofNullable(failure);
    }

    static UnitOutcome notClaimed() {
        return new UnitOutcome(Status.NOT_CLAIMED, 0, 0, 0, 0);
    }
}
