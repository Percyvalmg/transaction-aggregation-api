package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-memory source: each customer's records in arrival order, append-only, as the source
 * descriptions require. Subclasses implement one pagination scheme each, on top of this list, and
 * implement {@link TransactionSource} as it stands: none of them needed a change to the port.
 *
 * <p>A fetch can be made to fail on demand, to stand for a source that is down.
 */
public abstract class FakeSource implements TransactionSource {

    private final Source source;
    private final Map<UUID, List<Entry>> records = new ConcurrentHashMap<>();
    private final AtomicInteger fetches = new AtomicInteger();
    private final AtomicInteger sequence = new AtomicInteger();
    private volatile int failFromFetch = Integer.MAX_VALUE;

    protected FakeSource(Source source) {
        this.source = source;
    }

    /** One record with the position the source gave it in its own arrival order. */
    protected record Entry(long seq, CanonicalCandidate candidate) {}

    @Override
    public final Source source() {
        return source;
    }

    @Override
    public final SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
        int fetch = fetches.incrementAndGet();
        if (fetch >= failFromFetch) {
            throw new IllegalStateException("fake " + source + " is down");
        }
        return page(List.copyOf(records.getOrDefault(customerId, List.of())), cursor);
    }

    /** The page after {@code cursor} in this source's scheme. */
    protected abstract SourcePage page(List<Entry> arrivals, Optional<String> cursor);

    /** Appends records at the end of the customer's arrival order. */
    public final FakeSource append(UUID customerId, CanonicalCandidate... candidates) {
        List<Entry> list = records.computeIfAbsent(customerId, id -> new ArrayList<>());
        synchronized (list) {
            for (CanonicalCandidate candidate : candidates) {
                list.add(new Entry(sequence.incrementAndGet(), candidate));
            }
        }
        return this;
    }

    /** From the {@code n}-th fetch on (counting from 1, from now), every fetch fails. */
    public final void failFromFetch(int n) {
        failFromFetch = fetches.get() + n;
    }

    public final void heal() {
        failFromFetch = Integer.MAX_VALUE;
    }

    /** Fetches made so far, failed ones included. */
    public final int fetches() {
        return fetches.get();
    }

    /** The four fakes, one per pagination scheme of Story 1.2, each with a small page size. */
    public static List<FakeSource> all(int pageSize) {
        return List.of(
                new PageNumberCardSource(pageSize),
                new OpaqueTokenEftSource(pageSize),
                new SequenceCashVoucherSource(pageSize),
                new AfterIdPosSource(pageSize));
    }

    @Override
    public String toString() {
        return getClass().getSimpleName();
    }
}
