package com.percyvalmasuku.txagg.ingestion.domain;

/** How one source of a sync is doing. Stored by name in {@code sync_source_status.status}. */
public enum SourceSyncStatus {
    /** Its unit is running, or the sync is waiting for the cursor another unit holds. */
    IN_PROGRESS,
    /** Its unit read the source to the end. */
    DONE,
    /** Its unit failed, or the cursor was not obtained in time. */
    FAILED
}
