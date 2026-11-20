package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The port to the ingestion store: cursors with their leases, and canonical transactions. */
public interface IngestionStore {

    /**
     * Creates the cursor row of {@code (source, customerId)} if absent, then claims it for
     * {@code leaseHolder} until {@code lockedUntil}, provided no lease is held at {@code now}.
     *
     * @return the current cursor when claimed; empty when another unit holds the lease
     */
    Optional<ClaimedCursor> claim(Source source, UUID customerId, UUID leaseHolder, Instant now, Instant lockedUntil);

    /**
     * In one local transaction: inserts the transactions that are not stored yet, each with one
     * outbox row from which its {@code TransactionIngested} event is published, moves the cursor
     * from {@code expectedCursor} to {@code nextCursor} and extends the lease to {@code lockedUntil}.
     * A transaction already stored gets no outbox row.
     *
     * @return how many transactions were inserted (the rest were already stored) and the highest id
     *     of the outbox rows written for them
     * @throws LeaseLostException when the cursor is no longer {@code expectedCursor} or the lease is
     *     no longer {@code leaseHolder}'s; nothing is stored then
     */
    StoredPage storePage( // NOSONAR java:S107 one page write: each argument is a column or guard of it
            Source source,
            UUID customerId,
            UUID leaseHolder,
            Optional<String> expectedCursor,
            String nextCursor,
            List<CanonicalTransaction> transactions,
            Instant ingestedAt,
            Instant lockedUntil);

    /** Clears the lease if {@code leaseHolder} still holds it; a successor's lease is left alone. */
    void release(Source source, UUID customerId, UUID leaseHolder);

    /** The customers whose sources are polled. */
    List<UUID> registeredCustomers();

    /** @param cursor the cursor the unit starts from; empty for a source never read */
    record ClaimedCursor(Optional<String> cursor) {}
}
