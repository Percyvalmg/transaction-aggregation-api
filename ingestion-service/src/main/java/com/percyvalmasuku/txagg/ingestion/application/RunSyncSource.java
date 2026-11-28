package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One source of a sync (AD-11): the same unit of work scheduled polling runs (AD-3), for the sync's
 * customer, from the cursor, to the end of the source.
 *
 * <p>When another unit holds the cursor, the source stays {@code IN_PROGRESS} and the claim is
 * tried again every {@code retryInterval}; once claimed, this sync's own unit runs, so records that
 * arrived after the other unit's fetch are read too. No claim within {@code sourceWait} ends the
 * source {@code FAILED} with {@code TIMEOUT}. A unit that reads to the end ends it {@code DONE},
 * one that fails ends it {@code FAILED} with the reason the adapters give its failure; either way
 * with the highest outbox id the unit wrote.
 *
 * <p>Log lines carry only {@code customerId} and {@code source} (NFR5); the {@code syncId} comes
 * from the MDC the caller sets around the run ({@code SyncWorkers}), never as a key-value pair of
 * its own: a key both in the MDC and on the line would make the structured log drop the line.
 */
public class RunSyncSource {

    private static final String CUSTOMER_ID = "customerId";
    private static final String SOURCE = "source";
    private static final Logger log = LoggerFactory.getLogger(RunSyncSource.class);

    /** Waits between two claim attempts; {@code Thread::sleep} outside tests. */
    @FunctionalInterface
    public interface Pause {
        void pause(Duration duration) throws InterruptedException;
    }

    private final FetchSourceForCustomer unit;
    private final SyncStore store;
    private final FailureReasons reasons;
    private final Clock clock;
    private final Pause pause;
    private final Duration sourceWait;
    private final Duration retryInterval;

    public RunSyncSource(
            FetchSourceForCustomer unit,
            SyncStore store,
            FailureReasons reasons,
            Clock clock,
            Pause pause,
            Duration sourceWait,
            Duration retryInterval) {
        this.unit = Objects.requireNonNull(unit, "unit");
        this.store = Objects.requireNonNull(store, "store");
        this.reasons = Objects.requireNonNull(reasons, "reasons");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.pause = Objects.requireNonNull(pause, "pause");
        this.sourceWait = requirePositive(sourceWait, "sourceWait");
        this.retryInterval = requirePositive(retryInterval, "retryInterval");
    }

    /**
     * Runs {@code source} for the sync and records how it ended. A run interrupted while it waits
     * or while its unit fails records nothing: the source is failed when the service starts again.
     */
    public void run(UUID syncId, UUID customerId, Source source) {
        Instant deadline = clock.instant().plus(sourceWait);
        UnitOutcome outcome = runUnit(source, customerId);
        while (outcome.status() == UnitOutcome.Status.NOT_CLAIMED) {
            Instant now = clock.instant();
            if (!now.isBefore(deadline)) {
                end(syncId, customerId, source, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, 0);
                return;
            }
            Duration remaining = Duration.between(now, deadline);
            try {
                pause.pause(remaining.compareTo(retryInterval) < 0 ? remaining : retryInterval);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                log.atInfo()
                        .addKeyValue(CUSTOMER_ID, customerId)
                        .addKeyValue(SOURCE, source)
                        .log("Sync source stopped while waiting for its cursor");
                return;
            }
            outcome = runUnit(source, customerId);
        }
        if (outcome.status() == UnitOutcome.Status.SUCCEEDED) {
            end(syncId, customerId, source, SourceSyncStatus.DONE, null, outcome.lastOutboxId());
        } else if (Thread.currentThread().isInterrupted()) {
            // The service is stopping, not the source failing: nothing is recorded, as for a wait.
            log.atInfo()
                    .addKeyValue(CUSTOMER_ID, customerId)
                    .addKeyValue(SOURCE, source)
                    .log("Sync source stopped while it ran");
        } else {
            SyncFailureReason reason = outcome.failureCause()
                    .map(reasons::reasonOf)
                    .orElse(SyncFailureReason.SOURCE_UNAVAILABLE);
            end(syncId, customerId, source, SourceSyncStatus.FAILED, reason, outcome.lastOutboxId());
        }
    }

    /** The unit's outcome; a unit that throws instead of reporting is a failure with that cause. */
    private UnitOutcome runUnit(Source source, UUID customerId) {
        try {
            return unit.run(source, customerId);
        } catch (RuntimeException e) {
            return new UnitOutcome(UnitOutcome.Status.FAILED, 0, 0, 0, 0, 0, e);
        }
    }

    private void end(
            UUID syncId, UUID customerId, Source source, SourceSyncStatus status, SyncFailureReason reason,
            long lastOutboxId) {
        store.endSource(syncId, source, status, reason, lastOutboxId);
        log.atInfo()
                .addKeyValue(CUSTOMER_ID, customerId)
                .addKeyValue(SOURCE, source)
                .log("Sync source ended {}{}", status, reason == null ? "" : " (" + reason + ")");
    }

    private static Duration requirePositive(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return duration;
    }
}
