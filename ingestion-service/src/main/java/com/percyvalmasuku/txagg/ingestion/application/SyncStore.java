package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The port to the sync store: syncs, their sources, and what the relay has published. */
public interface SyncStore {

    /** True when {@code customerId} is in the customer registry. */
    boolean isRegistered(UUID customerId);

    /**
     * Stores a new sync and its sources, in one local transaction, unless its customer's last sync
     * (see {@link #last(UUID)}) is still in progress, or ended {@code COMPLETE} or {@code PARTIAL}
     * after {@code endedAfter}. The check and the insert are one atomic step: of concurrent calls
     * for one customer, at most one stores its sync, and none is a lock held by the application.
     *
     * @param endedAfter the start of the cooldown window: now minus the cooldown
     * @return false when nothing was stored
     */
    boolean create(Sync sync, Instant endedAfter);

    /**
     * The customer's last sync: the one in flight, otherwise the one that ended last; empty when the
     * customer has none.
     */
    Optional<Sync> last(UUID customerId);

    /** The sync {@code syncId} when it belongs to {@code customerId}; empty otherwise. */
    Optional<Sync> find(UUID syncId, UUID customerId);

    /**
     * Ends a source of a sync that is still {@code IN_PROGRESS}; a source already ended is left as
     * it is.
     *
     * @param failureReason null unless {@code status} is {@code FAILED}
     * @param lastOutboxId the highest outbox id its unit wrote; 0 when none
     */
    void endSource(
            UUID syncId, Source source, SourceSyncStatus status, SyncFailureReason failureReason, long lastOutboxId);

    /** Every sync still {@code IN_PROGRESS}, with its sources. */
    List<Sync> inProgress();

    /**
     * True when the relay has published past {@code outboxId}: no outbox row with an id up to it
     * is waiting to be published. A parked row no longer waits.
     */
    boolean publishedThrough(long outboxId);

    /**
     * Ends a sync that is still {@code IN_PROGRESS} with {@code status} at {@code completedAt}.
     *
     * @return false when it had already ended
     */
    boolean end(UUID syncId, SyncStatus status, Instant completedAt);

    /**
     * Fails every sync still {@code IN_PROGRESS} at {@code completedAt}, with every source still
     * {@code IN_PROGRESS}, which then has no failure reason.
     *
     * @return how many syncs were failed
     */
    int failInProgress(Instant completedAt);
}
