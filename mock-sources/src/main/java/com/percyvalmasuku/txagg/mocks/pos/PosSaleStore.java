package com.percyvalmasuku.txagg.mocks.pos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

/**
 * The POS source's sales, in memory and append-only. One source-wide sequence numbers the sales of
 * all merchants, so sale ids are unique across merchants. Each merchant's sales are kept in arrival
 * order, and every sale id maps to its merchant and position so a page can start after it.
 */
final class PosSaleStore {

    /**
     * One page of a merchant's sales.
     *
     * @param sales the sales after the requested one, in arrival order
     * @param more whether further sales of the merchant follow this page
     */
    record Page(List<PosSale> sales, boolean more) {}

    private record Position(UUID merchantId, int index) {}

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<UUID, List<PosSale>> byMerchant = new HashMap<>();
    private final Map<String, Position> bySaleId = new HashMap<>();
    private long lastSeq;

    /**
     * Appends {@code count} sales for the merchant at the end of arrival order.
     *
     * @param create makes the sale of a sequence number; its id must be new to the store
     * @return the new sales, in arrival order
     */
    List<PosSale> append(UUID merchantId, int count, LongFunction<PosSale> create) {
        lock.writeLock().lock();
        try {
            List<PosSale> sales = byMerchant.computeIfAbsent(merchantId, id -> new ArrayList<>());
            List<PosSale> added = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                PosSale created = create.apply(++lastSeq);
                if (bySaleId.containsKey(created.saleId())) {
                    throw new IllegalStateException("sale id is not new");
                }
                bySaleId.put(created.saleId(), new Position(merchantId, sales.size()));
                sales.add(created);
                added.add(created);
            }
            return List.copyOf(added);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** The merchants holding at least one sale. */
    Set<UUID> customers() {
        lock.readLock().lock();
        try {
            return byMerchant.entrySet().stream()
                    .filter(entry -> !entry.getValue().isEmpty())
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toUnmodifiableSet());
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * At most {@code limit} of the merchant's sales after {@code startingAfter}, or from the first
     * when it is null. Empty for an unknown merchant with no {@code startingAfter}.
     *
     * @return the page, or empty when {@code startingAfter} is not a sale of this merchant
     */
    Optional<Page> after(UUID merchantId, String startingAfter, int limit) {
        lock.readLock().lock();
        try {
            List<PosSale> sales = byMerchant.getOrDefault(merchantId, List.of());
            int from = 0;
            if (startingAfter != null) {
                Position position = bySaleId.get(startingAfter);
                if (position == null || !position.merchantId().equals(merchantId)) {
                    return Optional.empty();
                }
                from = position.index() + 1;
            }
            int to = (int) Math.min((long) from + limit, sales.size());
            return Optional.of(new Page(List.copyOf(sales.subList(from, to)), to < sales.size()));
        } finally {
            lock.readLock().unlock();
        }
    }
}
