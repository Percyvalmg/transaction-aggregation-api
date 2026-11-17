package com.percyvalmasuku.txagg.mocks.eft;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

/**
 * The EFT source's records, in memory and append-only: a record never moves and never disappears,
 * so a position in a customer's arrival order always addresses the same record. One sequence
 * numbers the records of all customers, so payment ids are unique across customers.
 */
final class EftPaymentStore {

    /**
     * One batch of a customer's records.
     *
     * @param items the records after the requested position, in arrival order
     * @param end the position after the last record of the batch: records of the customer returned
     *     so far
     */
    record Batch(List<EftPayment> items, long end) {}

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<UUID, List<EftPayment>> byCustomer = new HashMap<>();
    private long lastSequence;

    /**
     * Appends {@code count} records for the customer at the end of arrival order.
     *
     * @param create makes the record of a sequence number
     * @return the new records, in arrival order
     */
    List<EftPayment> append(UUID customerId, int count, LongFunction<EftPayment> create) {
        lock.writeLock().lock();
        try {
            List<EftPayment> records = byCustomer.computeIfAbsent(customerId, id -> new ArrayList<>());
            List<EftPayment> added = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                EftPayment created = create.apply(++lastSequence);
                records.add(created);
                added.add(created);
            }
            return List.copyOf(added);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** The customers holding at least one record. */
    Set<UUID> customers() {
        lock.readLock().lock();
        try {
            return byCustomer.entrySet().stream()
                    .filter(entry -> !entry.getValue().isEmpty())
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toUnmodifiableSet());
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * At most {@code limit} records after the first {@code from}; empty at the end or for an
     * unknown customer.
     *
     * @param from a position from 0 to the customer's current size
     * @throws IllegalArgumentException when {@code from} lies past the customer's current end
     */
    Batch after(UUID customerId, long from, int limit) {
        lock.readLock().lock();
        try {
            List<EftPayment> records = byCustomer.getOrDefault(customerId, List.of());
            if (from < 0 || from > records.size()) {
                throw new IllegalArgumentException("position past the end");
            }
            int to = (int) Math.min(from + limit, records.size());
            return new Batch(List.copyOf(records.subList((int) from, to)), to);
        } finally {
            lock.readLock().unlock();
        }
    }
}
