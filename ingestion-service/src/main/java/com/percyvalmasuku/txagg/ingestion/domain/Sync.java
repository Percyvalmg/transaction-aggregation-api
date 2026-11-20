package com.percyvalmasuku.txagg.ingestion.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An on-demand sync of one customer's sources (FR9, FR10), with one entry per source.
 *
 * @param completedAt when it ended; null while {@code IN_PROGRESS}
 */
public record Sync(
        UUID id, UUID customerId, SyncStatus status, Instant requestedAt, Instant completedAt,
        List<SyncSource> sources) {

    public Sync {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(requestedAt, "requestedAt");
        sources = List.copyOf(sources);
        if ((status == SyncStatus.IN_PROGRESS) != (completedAt == null)) {
            throw new IllegalArgumentException("a sync has a completion time exactly when it has ended");
        }
    }

    /** A new sync whose every source is {@code IN_PROGRESS}. */
    public static Sync requested(UUID id, UUID customerId, Instant requestedAt, List<Source> sources) {
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("a sync covers at least one source");
        }
        return new Sync(id, customerId, SyncStatus.IN_PROGRESS, requestedAt, null,
                sources.stream().map(SyncSource::inProgress).toList());
    }

    /** True once no source is {@code IN_PROGRESS}. */
    public boolean everySourceEnded() {
        return sources.stream().noneMatch(source -> source.status() == SourceSyncStatus.IN_PROGRESS);
    }

    /**
     * The status the sync ends with once its sources have ended: {@code FAILED} when every source
     * failed, {@code PARTIAL} when some did, {@code COMPLETE} when none did. Empty while a source is
     * still running.
     */
    public Optional<SyncStatus> endStatus() {
        if (!everySourceEnded()) {
            return Optional.empty();
        }
        long failed = sources.stream().filter(source -> source.status() == SourceSyncStatus.FAILED).count();
        if (failed == sources.size()) {
            return Optional.of(SyncStatus.FAILED);
        }
        return Optional.of(failed == 0 ? SyncStatus.COMPLETE : SyncStatus.PARTIAL);
    }

    /**
     * When the cooldown its end started is over: {@code completedAt} plus {@code cooldown} for a
     * sync that ended {@code COMPLETE} or {@code PARTIAL}. Empty while it is in progress and when it
     * {@code FAILED}, which starts no cooldown (AD-11).
     */
    public Optional<Instant> cooldownEndsAt(Duration cooldown) {
        return status == SyncStatus.COMPLETE || status == SyncStatus.PARTIAL
                ? Optional.of(completedAt.plus(cooldown))
                : Optional.empty();
    }

    /**
     * The outbox id the relay must have published past before the sync is {@code COMPLETE} or
     * {@code PARTIAL}: the highest one written by a {@code DONE} source; 0 when they wrote none. A
     * {@code FAILED} source's rows are not waited for.
     */
    public long outboxIdToPublish() {
        return sources.stream()
                .filter(source -> source.status() == SourceSyncStatus.DONE)
                .mapToLong(SyncSource::lastOutboxId)
                .max()
                .orElse(0);
    }
}
