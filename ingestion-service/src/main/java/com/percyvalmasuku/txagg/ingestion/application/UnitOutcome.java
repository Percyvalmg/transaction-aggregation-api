package com.percyvalmasuku.txagg.ingestion.application;

/**
 * How one unit of work ended.
 *
 * @param stored transactions inserted by this unit
 * @param duplicates valid records that were already stored
 * @param rejected records that could not be normalised and were skipped
 * @param pages pages committed
 */
public record UnitOutcome(Status status, int stored, int duplicates, int rejected, int pages) {

    public enum Status {
        /** Read to the end of the source; every fetched page is committed. */
        SUCCEEDED,
        /** A fetch or a store failed; the cursor stays after the last committed page. */
        FAILED,
        /** Another unit holds the cursor's lease; nothing ran. */
        NOT_CLAIMED
    }

    static UnitOutcome notClaimed() {
        return new UnitOutcome(Status.NOT_CLAIMED, 0, 0, 0, 0);
    }
}
