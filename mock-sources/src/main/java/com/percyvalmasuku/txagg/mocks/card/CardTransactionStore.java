package com.percyvalmasuku.txagg.mocks.card;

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
 * The card source's records, in memory and append-only: a record never moves and never disappears,
 * so a page number always addresses the same records. One sequence numbers the records of all
 * customers, so transaction ids are unique across customers.
 */
final class CardTransactionStore {

    /** One page of a customer's records and the customer's total. */
    record Slice(List<CardTransaction> content, long totalElements) {}

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<UUID, List<CardTransaction>> byCustomer = new HashMap<>();
    private long lastSequence;

    /**
     * Appends {@code count} records for the customer at the end of arrival order.
     *
     * @param create makes the record of a sequence number
     * @return the new records, in arrival order
     */
    List<CardTransaction> append(UUID customerId, int count, LongFunction<CardTransaction> create) {
        lock.writeLock().lock();
        try {
            List<CardTransaction> records = byCustomer.computeIfAbsent(customerId, id -> new ArrayList<>());
            List<CardTransaction> added = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                CardTransaction created = create.apply(++lastSequence);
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

    /** The records of one zero-based page; empty past the end or for an unknown customer. */
    Slice page(UUID customerId, int page, int size) {
        lock.readLock().lock();
        try {
            List<CardTransaction> records = byCustomer.getOrDefault(customerId, List.of());
            long from = (long) page * size;
            if (from >= records.size()) {
                return new Slice(List.of(), records.size());
            }
            int to = (int) Math.min(from + size, records.size());
            return new Slice(List.copyOf(records.subList((int) from, to)), records.size());
        } finally {
            lock.readLock().unlock();
        }
    }
}
