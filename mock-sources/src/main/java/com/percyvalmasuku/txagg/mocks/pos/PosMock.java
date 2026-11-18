package com.percyvalmasuku.txagg.mocks.pos;

import com.percyvalmasuku.txagg.mocks.admin.Source;
import com.percyvalmasuku.txagg.mocks.admin.SourceEmitter;
import com.percyvalmasuku.txagg.mocks.config.MockProperties;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The {@code POS} source: its sales, seeded at start-up for every demo customer, and the way new
 * ones are appended.
 */
@Component
public class PosMock implements SourceEmitter {

    /** Sales each demo customer has at start-up. */
    static final int SEED_RECORDS_PER_CUSTOMER = 25;

    /** Spacing of seed sales, counted back from start-up. */
    private static final Duration SEED_SPACING = Duration.ofMinutes(47);

    private final PosSaleStore store = new PosSaleStore();
    private final PosRecordFactory factory;

    public PosMock(DemoCustomers customers, MockProperties properties, Clock clock) {
        this.factory = new PosRecordFactory(properties.seed());
        seed(customers.ids(), clock.instant());
    }

    /** Interleaves the customers in arrival order; times step forward up to start-up. */
    private void seed(List<UUID> customerIds, Instant startUp) {
        int total = SEED_RECORDS_PER_CUSTOMER * customerIds.size();
        for (int k = 0; k < total; k++) {
            Instant at = startUp.minus(SEED_SPACING.multipliedBy((long) total - k));
            store.append(customerIds.get(k % customerIds.size()), 1, seq -> factory.create(seq, at));
        }
    }

    @Override
    public Source source() {
        return Source.POS;
    }

    @Override
    public List<String> emit(UUID customerId, int count, Instant transactedAt) {
        return store.append(customerId, count, seq -> factory.create(seq, transactedAt)).stream()
                .map(PosSale::saleId)
                .toList();
    }

    @Override
    public Set<UUID> customers() {
        return store.customers();
    }

    Optional<PosSaleStore.Page> after(UUID merchantId, String startingAfter, int limit) {
        return store.after(merchantId, startingAfter, limit);
    }
}
