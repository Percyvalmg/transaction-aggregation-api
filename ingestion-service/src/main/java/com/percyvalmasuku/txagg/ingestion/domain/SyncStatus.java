package com.percyvalmasuku.txagg.ingestion.domain;

/** The overall status of a sync. Stored by name in {@code sync_job.status}. */
public enum SyncStatus {
    /** A source is still running, or the rows of its {@code DONE} sources are not all published yet. */
    IN_PROGRESS,
    /**
     * Every source is {@code DONE} and the rows they stored are published; a row the relay parked
     * after its last attempt no longer holds a sync back.
     */
    COMPLETE,
    /** At least one source {@code DONE}, with its rows published, and at least one {@code FAILED}. */
    PARTIAL,
    /** Every source {@code FAILED}. */
    FAILED
}
