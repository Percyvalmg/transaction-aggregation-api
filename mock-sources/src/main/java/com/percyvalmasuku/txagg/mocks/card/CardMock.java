package com.percyvalmasuku.txagg.mocks.card;

import com.percyvalmasuku.txagg.mocks.admin.Source;
import com.percyvalmasuku.txagg.mocks.admin.SourceEmitter;
import com.percyvalmasuku.txagg.mocks.config.MockProperties;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The {@code CARD} source: its records, seeded at start-up for every demo customer, and the way new
 * ones are appended.
 */
@Component
public class CardMock implements SourceEmitter {

    /** Records each demo customer has at start-up. */
    static final int SEED_RECORDS_PER_CUSTOMER = 25;

    /** Spacing of seed records, counted back from start-up. */
    private static final Duration SEED_SPACING = Duration.ofMinutes(53);

    private final CardTransactionStore store = new CardTransactionStore();
    private final CardRecordFactory factory;

    public CardMock(DemoCustomers customers, MockProperties properties, Clock clock) {
        this.factory = new CardRecordFactory(properties.seed());
        seed(customers.ids(), clock.instant());
    }

    /** Interleaves the customers in arrival order; times step forward up to start-up. */
    private void seed(List<UUID> customerIds, Instant startUp) {
        int total = SEED_RECORDS_PER_CUSTOMER * customerIds.size();
        for (int k = 0; k < total; k++) {
            Instant transactedAt = startUp.minus(SEED_SPACING.multipliedBy((long) total - k));
            store.append(customerIds.get(k % customerIds.size()), 1,
                    sequence -> factory.create(sequence, transactedAt));
        }
    }

    @Override
    public Source source() {
        return Source.CARD;
    }

    @Override
    public List<String> emit(UUID customerId, int count, Instant transactedAt) {
        return store.append(customerId, count, sequence -> factory.create(sequence, transactedAt)).stream()
                .map(CardTransaction::transactionId)
                .toList();
    }

    @Override
    public Set<UUID> customers() {
        return store.customers();
    }

    CardTransactionStore.Slice page(UUID customerId, int page, int size) {
        return store.page(customerId, page, size);
    }
}
