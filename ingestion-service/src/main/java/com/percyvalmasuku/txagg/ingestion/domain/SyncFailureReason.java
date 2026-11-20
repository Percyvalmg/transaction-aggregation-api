package com.percyvalmasuku.txagg.ingestion.domain;

/**
 * Why a source of a sync failed: a code only, never the failure's text. Stored by name in
 * {@code sync_source_status.failure_reason}.
 */
public enum SyncFailureReason {
    /** The source failed the call or answered with something unusable. */
    SOURCE_UNAVAILABLE,
    /** The source did not answer in time, or its cursor was not obtained in time. */
    TIMEOUT,
    /** The source's circuit breaker or bulkhead refused the call. */
    REJECTED
}
