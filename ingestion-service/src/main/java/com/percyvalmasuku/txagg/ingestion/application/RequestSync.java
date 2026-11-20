package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A customer requests a sync of their own sources (FR9, AD-11): the sync is stored with every
 * source {@code IN_PROGRESS}, then each source is started on its own execution, and the sync is
 * returned without waiting for any of them. Customers are never registered on demand.
 *
 * <p>Log lines carry only {@code syncId}, {@code customerId} and {@code source} (NFR5).
 */
public class RequestSync {

    private static final String SYNC_ID = "syncId";
    private static final String CUSTOMER_ID = "customerId";
    private static final String SOURCE = "source";
    private static final Logger log = LoggerFactory.getLogger(RequestSync.class);

    private final SyncStore store;
    private final SyncDispatcher dispatcher;
    private final Clock clock;
    private final List<Source> sources;

    /** @param sources the sources a sync covers: every source the unit has an adapter for */
    public RequestSync(SyncStore store, SyncDispatcher dispatcher, Clock clock, Collection<Source> sources) {
        this.store = Objects.requireNonNull(store, "store");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sources = List.copyOf(sources);
        if (this.sources.isEmpty()) {
            throw new IllegalArgumentException("a sync covers at least one source");
        }
    }

    /**
     * Creates and starts a sync for {@code customerId}.
     *
     * @return the new sync, every source {@code IN_PROGRESS}
     * @throws CustomerNotRegisteredException when the customer is not in the registry
     */
    public Sync request(UUID customerId) {
        Objects.requireNonNull(customerId, CUSTOMER_ID);
        if (!store.isRegistered(customerId)) {
            throw new CustomerNotRegisteredException();
        }
        // At the precision the database keeps, so the 202 and every later read show the same time.
        Instant requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Sync sync = Sync.requested(UUID.randomUUID(), customerId, requestedAt, sources);
        store.create(sync);
        log.atInfo()
                .addKeyValue(SYNC_ID, sync.id())
                .addKeyValue(CUSTOMER_ID, customerId)
                .log("Sync requested");
        for (Source source : sources) {
            start(sync, source);
        }
        return sync;
    }

    /** A source that cannot be started fails at once, so the sync can still end. */
    private void start(Sync sync, Source source) {
        try {
            dispatcher.dispatch(sync.id(), sync.customerId(), source);
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue(SYNC_ID, sync.id())
                    .addKeyValue(CUSTOMER_ID, sync.customerId())
                    .addKeyValue(SOURCE, source)
                    .log("Sync source could not be started ({})", e.getClass().getSimpleName());
            store.endSource(sync.id(), source, SourceSyncStatus.FAILED, SyncFailureReason.SOURCE_UNAVAILABLE, 0);
        }
    }
}
