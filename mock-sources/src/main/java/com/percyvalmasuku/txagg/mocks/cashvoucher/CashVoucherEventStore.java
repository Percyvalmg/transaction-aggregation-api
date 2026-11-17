package com.percyvalmasuku.txagg.mocks.cashvoucher;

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
 * The cash-voucher source's events, in memory and append-only. One source-wide {@code seq} numbers
 * the events of all customers, so a customer's events are always in increasing {@code seq} order
 * and event ids are unique across customers.
 */
final class CashVoucherEventStore {

    /**
     * One batch of a customer's events.
     *
     * @param events the events with {@code seq} after the requested one, in {@code seq} order
     * @param lastSeq the highest {@code seq} returned, or the requested one when none is
     */
    record Batch(List<CashVoucherEvent> events, long lastSeq) {}

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<UUID, List<CashVoucherEvent>> byCustomer = new HashMap<>();
    private long lastSeq;

    /**
     * Appends {@code count} events for the customer at the end of arrival order.
     *
     * @param create makes the event of a {@code seq}; the event must carry that {@code seq}
     * @return the new events, in arrival order
     */
    List<CashVoucherEvent> append(UUID customerId, int count, LongFunction<CashVoucherEvent> create) {
        lock.writeLock().lock();
        try {
            List<CashVoucherEvent> events = byCustomer.computeIfAbsent(customerId, id -> new ArrayList<>());
            List<CashVoucherEvent> added = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                long seq = ++lastSeq;
                CashVoucherEvent created = create.apply(seq);
                if (created.seq() != seq) {
                    throw new IllegalStateException("event does not carry its seq");
                }
                events.add(created);
                added.add(created);
            }
            return List.copyOf(added);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** The customers holding at least one event. */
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
     * At most {@code max} of the customer's events with {@code seq > sinceSeq}; empty at the end,
     * past the end or for an unknown customer, with {@code lastSeq} echoing {@code sinceSeq}.
     */
    Batch after(UUID customerId, long sinceSeq, int max) {
        lock.readLock().lock();
        try {
            List<CashVoucherEvent> events = byCustomer.getOrDefault(customerId, List.of());
            int from = firstAfter(events, sinceSeq);
            int to = (int) Math.min((long) from + max, events.size());
            List<CashVoucherEvent> batch = List.copyOf(events.subList(from, to));
            return new Batch(batch, batch.isEmpty() ? sinceSeq : batch.getLast().seq());
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Index of the first event whose {@code seq} is greater than {@code sinceSeq}: a binary search. */
    private static int firstAfter(List<CashVoucherEvent> events, long sinceSeq) {
        int low = 0;
        int high = events.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (events.get(mid).seq() <= sinceSeq) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }
}
