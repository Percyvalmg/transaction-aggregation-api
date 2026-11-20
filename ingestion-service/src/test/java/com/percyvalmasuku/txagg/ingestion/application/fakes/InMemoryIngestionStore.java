package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.LeaseLostException;
import com.percyvalmasuku.txagg.ingestion.application.StoredPage;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The store's contract in memory, for unit tests of the use case: a page is all or nothing, the
 * cursor advance is a compare-and-set guarded by the lease holder. A page store can be made to
 * fail on demand.
 */
public final class InMemoryIngestionStore implements IngestionStore {

    /** One cursor row. */
    public record Cursor(String cursor, Instant lockedUntil, UUID leaseHolder) {}

    private record Key(Source source, UUID customerId) {}

    private record TxnKey(Source source, String sourceTxnId) {}

    private final Map<Key, Cursor> cursors = new HashMap<>();
    private final Map<TxnKey, CanonicalTransaction> transactions = new LinkedHashMap<>();
    private final List<UUID> registry = new ArrayList<>();
    private boolean failNextStore;
    private boolean failNextClaim;
    private boolean failNextRelease;
    private boolean failNextRegistryRead;
    private int releases;
    private long outboxIds;

    @Override
    public synchronized Optional<ClaimedCursor> claim(
            Source source, UUID customerId, UUID leaseHolder, Instant now, Instant lockedUntil) {
        if (failNextClaim) {
            failNextClaim = false;
            throw new IllegalStateException("store is down");
        }
        Key key = new Key(source, customerId);
        Cursor row = cursors.computeIfAbsent(key, k -> new Cursor(null, null, null));
        if (row.lockedUntil() != null && !row.lockedUntil().isBefore(now)) {
            return Optional.empty();
        }
        cursors.put(key, new Cursor(row.cursor(), lockedUntil, leaseHolder));
        return Optional.of(new ClaimedCursor(Optional.ofNullable(row.cursor())));
    }

    @Override
    public synchronized StoredPage storePage(
            Source source,
            UUID customerId,
            UUID leaseHolder,
            Optional<String> expectedCursor,
            String nextCursor,
            List<CanonicalTransaction> page,
            Instant ingestedAt,
            Instant lockedUntil) {
        if (failNextStore) {
            failNextStore = false;
            throw new IllegalStateException("store is down");
        }
        Key key = new Key(source, customerId);
        Cursor row = cursors.get(key);
        if (row == null
                || !leaseHolder.equals(row.leaseHolder())
                || !Objects.equals(row.cursor(), expectedCursor.orElse(null))) {
            throw new LeaseLostException("lost");
        }
        int inserted = 0;
        for (CanonicalTransaction transaction : page) {
            if (transactions.putIfAbsent(new TxnKey(transaction.source(), transaction.sourceTxnId()), transaction)
                    == null) {
                inserted++;
                outboxIds++;
            }
        }
        cursors.put(key, new Cursor(nextCursor, lockedUntil, leaseHolder));
        return new StoredPage(inserted, inserted == 0 ? 0 : outboxIds);
    }

    @Override
    public synchronized void release(Source source, UUID customerId, UUID leaseHolder) {
        releases++;
        if (failNextRelease) {
            failNextRelease = false;
            throw new IllegalStateException("store is down");
        }
        Key key = new Key(source, customerId);
        Cursor row = cursors.get(key);
        if (row != null && leaseHolder.equals(row.leaseHolder())) {
            cursors.put(key, new Cursor(row.cursor(), null, null));
        }
    }

    @Override
    public synchronized List<UUID> registeredCustomers() {
        if (failNextRegistryRead) {
            failNextRegistryRead = false;
            throw new IllegalStateException("store is down");
        }
        return List.copyOf(registry);
    }

    public synchronized InMemoryIngestionStore register(UUID... customerIds) {
        registry.addAll(List.of(customerIds));
        return this;
    }

    public synchronized void failNextRegistryRead() {
        failNextRegistryRead = true;
    }

    public synchronized Cursor cursor(Source source, UUID customerId) {
        return cursors.get(new Key(source, customerId));
    }

    public synchronized void setCursor(Source source, UUID customerId, Cursor cursor) {
        cursors.put(new Key(source, customerId), cursor);
    }

    public synchronized List<CanonicalTransaction> transactions() {
        return List.copyOf(transactions.values());
    }

    public synchronized void failNextStore() {
        failNextStore = true;
    }

    public synchronized void failNextClaim() {
        failNextClaim = true;
    }

    public synchronized void failNextRelease() {
        failNextRelease = true;
    }

    public synchronized int releases() {
        return releases;
    }
}
