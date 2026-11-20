package com.percyvalmasuku.txagg.ingestion.domain;

import java.util.Objects;

/**
 * One source of a sync.
 *
 * @param failureReason why it failed; null unless {@code FAILED}, and null too for a source failed
 *     because the service stopped while it ran
 * @param lastOutboxId the highest id of the outbox rows its unit wrote; 0 when none
 */
public record SyncSource(Source source, SourceSyncStatus status, SyncFailureReason failureReason, long lastOutboxId) {

    public SyncSource {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(status, "status");
        if (failureReason != null && status != SourceSyncStatus.FAILED) {
            throw new IllegalArgumentException("only a failed source has a failure reason");
        }
        if (lastOutboxId < 0) {
            throw new IllegalArgumentException("an outbox id is never negative");
        }
    }

    /** A source whose unit has not ended yet. */
    public static SyncSource inProgress(Source source) {
        return new SyncSource(source, SourceSyncStatus.IN_PROGRESS, null, 0);
    }
}
