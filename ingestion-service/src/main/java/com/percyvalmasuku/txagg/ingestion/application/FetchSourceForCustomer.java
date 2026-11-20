package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Normalisation;
import com.percyvalmasuku.txagg.ingestion.domain.RejectionReason;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The only ingestion unit of work (AD-3): fetch one source for one customer from its cursor.
 *
 * <p>The unit claims the cursor with a lease, then reads page after page until the source returns
 * an empty page. Each page is normalised and stored together with the cursor advance and a lease
 * extension, in one local transaction. Records that cannot be normalised are skipped and counted.
 * The lease is cleared when the unit ends, whether it succeeded or failed.
 *
 * <p>Each claimed unit's outcome, and each committed page's stored and skipped records, are
 * reported to {@link IngestionMetrics}. A unit skipped because another holder has the lease reports
 * nothing; a claim that throws is a failure.
 *
 * <p>Log lines carry only {@code source}, {@code customerId}, {@code transactionId} and, for a
 * skipped record, the rejection {@code reason}, which holds no source data (NFR5).
 */
public class FetchSourceForCustomer {

    private static final Logger log = LoggerFactory.getLogger(FetchSourceForCustomer.class);
    private static final String SOURCE = "source";
    private static final String CUSTOMER_ID = "customerId";

    private final IngestionStore store;
    private final Map<Source, TransactionSource> sources;
    private final Clock clock;
    private final Duration lease;
    private final IngestionMetrics metrics;

    public FetchSourceForCustomer(
            IngestionStore store,
            Collection<TransactionSource> sources,
            Clock clock,
            Duration lease,
            IngestionMetrics metrics) {
        this.store = Objects.requireNonNull(store, "store");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.lease = Objects.requireNonNull(lease, "lease");
        if (lease.isNegative() || lease.isZero()) {
            throw new IllegalArgumentException("the cursor lease must be positive");
        }
        Map<Source, TransactionSource> bySource = new EnumMap<>(Source.class);
        for (TransactionSource source : sources) {
            if (bySource.put(source.source(), source) != null) {
                throw new IllegalArgumentException("two TransactionSource adapters for " + source.source());
            }
        }
        this.sources = Map.copyOf(bySource);
    }

    /** Runs the unit for {@code source} and {@code customerId}. */
    public UnitOutcome run(Source source, UUID customerId) {
        TransactionSource adapter = sources.get(source);
        if (adapter == null) {
            throw new IllegalArgumentException("no TransactionSource adapter for " + source);
        }
        UUID leaseHolder = UUID.randomUUID();
        Instant now = clock.instant();
        Optional<IngestionStore.ClaimedCursor> claim;
        try {
            claim = store.claim(source, customerId, leaseHolder, now, now.plus(lease));
        } catch (RuntimeException e) {
            // Nothing was claimed, so there is nothing to release.
            logFailure(source, customerId, e);
            metrics.unitFailed(source, e);
            return new Counts().failed(e);
        }
        if (claim.isEmpty()) {
            return UnitOutcome.notClaimed();
        }

        Counts counts = new Counts();
        try {
            Optional<String> cursor = claim.get().cursor();
            while (true) {
                SourcePage page = adapter.fetchPage(customerId, cursor);
                if (page.isEmpty()) {
                    metrics.unitSucceeded(source);
                    return counts.outcome(UnitOutcome.Status.SUCCEEDED);
                }
                String next = page.nextCursor().orElseThrow();
                if (cursor.isPresent() && cursor.get().equals(next)) {
                    throw new IllegalStateException("the source returned records without moving its cursor");
                }
                List<CanonicalTransaction> accepted = normalise(page, source, customerId, counts);
                Instant pageTime = clock.instant();
                StoredPage stored = store.storePage(
                        source, customerId, leaseHolder, cursor, next, accepted, pageTime, pageTime.plus(lease));
                int inserted = stored.inserted();
                counts.stored += inserted;
                counts.lastOutboxId = Math.max(counts.lastOutboxId, stored.lastOutboxId());
                counts.duplicates += accepted.size() - inserted;
                counts.pages++;
                // Counted only once the page is committed, so a failed page is never counted.
                metrics.pageCommitted(source, inserted, page.candidates().size() - accepted.size());
                cursor = Optional.of(next);
            }
        } catch (RuntimeException e) {
            logFailure(source, customerId, e);
            metrics.unitFailed(source, e);
            return counts.failed(e);
        } finally {
            release(source, customerId, leaseHolder);
        }
    }

    private List<CanonicalTransaction> normalise(
            SourcePage page, Source source, UUID customerId, Counts counts) {
        List<CanonicalTransaction> accepted = new ArrayList<>(page.candidates().size());
        for (CanonicalCandidate candidate : page.candidates()) {
            switch (candidate.normalise(source, customerId)) {
                case Normalisation.Accepted(CanonicalTransaction transaction) -> accepted.add(transaction);
                case Normalisation.Rejected(String sourceTxnId, RejectionReason reason) -> {
                    counts.rejected++;
                    log.atWarn()
                            .addKeyValue(SOURCE, source)
                            .addKeyValue(CUSTOMER_ID, customerId)
                            .addKeyValue("transactionId", sourceTxnId)
                            .addKeyValue("reason", reason)
                            .log("Skipped a source record that could not be normalised");
                }
            }
        }
        return accepted;
    }

    private static void logFailure(Source source, UUID customerId, RuntimeException e) {
        // The exception's message may carry source data; only its type is logged.
        log.atWarn()
                .addKeyValue(SOURCE, source)
                .addKeyValue(CUSTOMER_ID, customerId)
                .log("Ingestion unit failed ({}); the cursor stays after the last committed page",
                        e.getClass().getSimpleName());
    }

    private void release(Source source, UUID customerId, UUID leaseHolder) {
        try {
            store.release(source, customerId, leaseHolder);
        } catch (RuntimeException e) {
            // The lease then expires on its own.
            log.atWarn()
                    .addKeyValue(SOURCE, source)
                    .addKeyValue(CUSTOMER_ID, customerId)
                    .log("Could not release the cursor lease ({})", e.getClass().getSimpleName());
        }
    }

    private static final class Counts {
        int stored;
        int duplicates;
        int rejected;
        int pages;
        long lastOutboxId;

        UnitOutcome outcome(UnitOutcome.Status status) {
            return new UnitOutcome(status, stored, duplicates, rejected, pages, lastOutboxId, null);
        }

        UnitOutcome failed(RuntimeException cause) {
            return new UnitOutcome(
                    UnitOutcome.Status.FAILED, stored, duplicates, rejected, pages, lastOutboxId, cause);
        }
    }
}
