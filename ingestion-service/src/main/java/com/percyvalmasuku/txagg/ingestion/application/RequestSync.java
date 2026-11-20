package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A customer requests a sync of their own sources (FR9, FR11, FR12, AD-11): the sync is stored with
 * every source {@code IN_PROGRESS}, then each source is started on its own execution, and the sync
 * is returned without waiting for any of them. Customers are never registered on demand.
 *
 * <p>A customer has at most one sync in flight: a request while one is in flight gets that sync,
 * and a request inside the cooldown after a sync ended {@code COMPLETE} or {@code PARTIAL} is
 * refused. The store decides both in the step that stores a sync, so concurrent requests cannot
 * start two; this class holds no lock.
 *
 * <p>Log lines carry only {@code syncId}, {@code customerId} and {@code source} (NFR5).
 */
public class RequestSync {

    /**
     * A request the store refused is answered from the customer's last sync. Only when that sync
     * ended between the two steps without starting a cooldown is the request tried again.
     */
    static final int MAX_ATTEMPTS = 3;

    private static final String SYNC_ID = "syncId";
    private static final String CUSTOMER_ID = "customerId";
    private static final String SOURCE = "source";
    private static final Logger log = LoggerFactory.getLogger(RequestSync.class);

    private final SyncStore store;
    private final SyncDispatcher dispatcher;
    private final Clock clock;
    private final List<Source> sources;
    private final Duration cooldown;

    /**
     * @param sources the sources a sync covers: every source the unit has an adapter for
     * @param cooldown how long after a sync ended {@code COMPLETE} or {@code PARTIAL} no other one
     *     starts; zero for none
     */
    public RequestSync(
            SyncStore store, SyncDispatcher dispatcher, Clock clock, Collection<Source> sources, Duration cooldown) {
        this.store = Objects.requireNonNull(store, "store");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sources = List.copyOf(sources);
        this.cooldown = Objects.requireNonNull(cooldown, "cooldown");
        if (this.sources.isEmpty()) {
            throw new IllegalArgumentException("a sync covers at least one source");
        }
        if (cooldown.isNegative()) {
            throw new IllegalArgumentException("the cooldown is not negative");
        }
    }

    /**
     * Creates and starts a sync for {@code customerId}, or returns the one already in flight.
     *
     * @return the new sync, every source {@code IN_PROGRESS}, or the customer's sync in flight
     * @throws CustomerNotRegisteredException when the customer is not in the registry
     * @throws SyncCoolingDownException inside the cooldown after the customer's last sync ended
     *     {@code COMPLETE} or {@code PARTIAL}
     */
    public Sync request(UUID customerId) {
        Objects.requireNonNull(customerId, CUSTOMER_ID);
        if (!store.isRegistered(customerId)) {
            throw new CustomerNotRegisteredException();
        }
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            // At the precision the database keeps, so the 202 and every later read show the same time.
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            Sync sync = Sync.requested(UUID.randomUUID(), customerId, now, sources);
            if (store.create(sync, now.minus(cooldown))) {
                log.atInfo()
                        .addKeyValue(SYNC_ID, sync.id())
                        .addKeyValue(CUSTOMER_ID, customerId)
                        .log("Sync requested");
                for (Source source : sources) {
                    start(sync, source);
                }
                return sync;
            }
            Optional<Sync> inFlight = inFlightOrCoolingDown(customerId, now);
            if (inFlight.isPresent()) {
                return inFlight.get();
            }
        }
        throw new IllegalStateException("no sync stored or refused after " + MAX_ATTEMPTS + " attempts");
    }

    /**
     * Answers a request the store refused, from the customer's last sync as it is now.
     *
     * @return the sync in flight; empty when the last sync has since ended without a cooldown
     *     running, so the request may be tried again
     * @throws SyncCoolingDownException when the last sync's cooldown still runs
     */
    private Optional<Sync> inFlightOrCoolingDown(UUID customerId, Instant now) {
        Optional<Sync> last = store.last(customerId);
        if (last.isEmpty()) {
            return Optional.empty();
        }
        Sync sync = last.get();
        if (sync.status() == SyncStatus.IN_PROGRESS) {
            log.atInfo()
                    .addKeyValue(SYNC_ID, sync.id())
                    .addKeyValue(CUSTOMER_ID, customerId)
                    .log("Sync already in flight");
            return last;
        }
        Optional<Instant> cooldownEnd = sync.cooldownEndsAt(cooldown).filter(now::isBefore);
        if (cooldownEnd.isPresent()) {
            log.atInfo()
                    .addKeyValue(SYNC_ID, sync.id())
                    .addKeyValue(CUSTOMER_ID, customerId)
                    .log("Sync refused inside the cooldown");
            throw new SyncCoolingDownException(Duration.between(now, cooldownEnd.get()));
        }
        return Optional.empty();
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
