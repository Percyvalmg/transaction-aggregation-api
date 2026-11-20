package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ends syncs (AD-11). A sync whose every source failed is {@code FAILED} at once. One whose sources
 * have all ended otherwise is {@code COMPLETE} or {@code PARTIAL} only once the relay has published
 * past the highest outbox id its {@code DONE} sources wrote: complete means ingested and published,
 * not categorised. The relay itself is not touched.
 *
 * <p>Log lines carry only {@code syncId} and {@code customerId} (NFR5).
 */
public class CompleteSyncs {

    private static final Logger log = LoggerFactory.getLogger(CompleteSyncs.class);

    private final SyncStore store;
    private final Clock clock;

    public CompleteSyncs(SyncStore store, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Ends every sync that can end now.
     *
     * @return how many syncs were ended
     */
    public int completeEnded() {
        int ended = 0;
        for (Sync sync : store.inProgress()) {
            Optional<SyncStatus> status = sync.endStatus().filter(end -> canEnd(sync, end));
            if (status.isEmpty()) {
                continue;
            }
            if (store.end(sync.id(), status.get(), clock.instant())) {
                ended++;
                log.atInfo()
                        .addKeyValue("syncId", sync.id())
                        .addKeyValue("customerId", sync.customerId())
                        .log("Sync ended {}", status.get());
            }
        }
        return ended;
    }

    /** A FAILED sync ends at once; any other waits until the rows of its DONE sources are published. */
    private boolean canEnd(Sync sync, SyncStatus status) {
        return status == SyncStatus.FAILED || store.publishedThrough(sync.outboxIdToPublish());
    }

    /**
     * Fails every sync left {@code IN_PROGRESS} by a previous run of the service, with its
     * unfinished sources, so no customer stays blocked by a sync nothing runs any more. Called once
     * at start-up, before any sync can be requested.
     *
     * @return how many syncs were failed
     */
    public int failInterrupted() {
        int failed = store.failInProgress(clock.instant());
        if (failed > 0) {
            log.atWarn().log("Failed {} sync(s) left in progress when the service last stopped", failed);
        }
        return failed;
    }
}
