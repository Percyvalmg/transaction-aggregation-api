package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.SyncStore;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The sync store's contract in memory, for unit tests of the sync use cases. The outbox is a single
 * number: every row up to {@link #publishThrough(long)} is published.
 */
public final class InMemorySyncStore implements SyncStore {

    private final Set<UUID> registry = new HashSet<>();
    private final Map<UUID, Sync> syncs = new LinkedHashMap<>();
    private long publishedThrough;

    public synchronized void register(UUID customerId) {
        registry.add(customerId);
    }

    /** Every outbox row up to {@code outboxId} is now published. */
    public synchronized void publishThrough(long outboxId) {
        publishedThrough = outboxId;
    }

    public synchronized List<Sync> all() {
        return List.copyOf(syncs.values());
    }

    public synchronized Sync get(UUID syncId) {
        return syncs.get(syncId);
    }

    /** Stores {@code sync} as it is, for a test that starts from a given state. */
    public synchronized void put(Sync sync) {
        syncs.put(sync.id(), sync);
    }

    @Override
    public synchronized boolean isRegistered(UUID customerId) {
        return registry.contains(customerId);
    }

    /** The store's rule, decided while holding the store's monitor: atomic, like the one statement on PostgreSQL. */
    @Override
    public synchronized boolean create(Sync sync, Instant endedAfter) {
        Optional<Sync> last = last(sync.customerId());
        boolean refused = last.isPresent() && (last.get().status() == SyncStatus.IN_PROGRESS
                || last.get().cooldownEndsAt(Duration.ZERO).filter(endedAfter::isBefore).isPresent());
        if (refused) {
            return false;
        }
        if (syncs.putIfAbsent(sync.id(), sync) != null) {
            throw new IllegalStateException("duplicate sync");
        }
        return true;
    }

    @Override
    public synchronized Optional<Sync> last(UUID customerId) {
        return syncs.values().stream()
                .filter(sync -> sync.customerId().equals(customerId))
                .max(Comparator.comparing((Sync sync) -> sync.completedAt() == null)
                        .thenComparing(Sync::completedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(Sync::requestedAt));
    }

    @Override
    public synchronized Optional<Sync> find(UUID syncId, UUID customerId) {
        return Optional.ofNullable(syncs.get(syncId)).filter(sync -> sync.customerId().equals(customerId));
    }

    @Override
    public synchronized void endSource(
            UUID syncId, Source source, SourceSyncStatus status, SyncFailureReason failureReason, long lastOutboxId) {
        Sync sync = syncs.get(syncId);
        List<SyncSource> sources = new ArrayList<>();
        for (SyncSource current : sync.sources()) {
            sources.add(current.source() == source && current.status() == SourceSyncStatus.IN_PROGRESS
                    ? new SyncSource(source, status, failureReason, lastOutboxId)
                    : current);
        }
        syncs.put(syncId, new Sync(
                sync.id(), sync.customerId(), sync.status(), sync.requestedAt(), sync.completedAt(), sources));
    }

    @Override
    public synchronized List<Sync> inProgress() {
        return syncs.values().stream().filter(sync -> sync.status() == SyncStatus.IN_PROGRESS).toList();
    }

    @Override
    public synchronized boolean publishedThrough(long outboxId) {
        return outboxId <= publishedThrough;
    }

    @Override
    public synchronized boolean end(UUID syncId, SyncStatus status, Instant completedAt) {
        Sync sync = syncs.get(syncId);
        if (sync == null || sync.status() != SyncStatus.IN_PROGRESS) {
            return false;
        }
        syncs.put(syncId, new Sync(sync.id(), sync.customerId(), status, sync.requestedAt(), completedAt,
                sync.sources()));
        return true;
    }

    @Override
    public synchronized int failInProgress(Instant completedAt) {
        int failed = 0;
        for (Sync sync : inProgress()) {
            List<SyncSource> sources = sync.sources().stream()
                    .map(source -> source.status() == SourceSyncStatus.IN_PROGRESS
                            ? new SyncSource(source.source(), SourceSyncStatus.FAILED, null, 0)
                            : source)
                    .toList();
            syncs.put(sync.id(), new Sync(
                    sync.id(), sync.customerId(), SyncStatus.FAILED, sync.requestedAt(), completedAt, sources));
            failed++;
        }
        return failed;
    }
}
