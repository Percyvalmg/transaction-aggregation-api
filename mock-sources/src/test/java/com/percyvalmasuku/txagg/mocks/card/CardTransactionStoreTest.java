package com.percyvalmasuku.txagg.mocks.card;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The store names only the customers it holds records for. */
class CardTransactionStoreTest {

    private final CardRecordFactory factory = new CardRecordFactory(1L);

    @Test
    void anEmptyStoreHoldsNoCustomer() {
        CardTransactionStore store = new CardTransactionStore();

        assertThat(store.customers()).isEmpty();
    }

    @Test
    void customersAreThoseWithRecordsOnly() {
        CardTransactionStore store = new CardTransactionStore();
        UUID holder = UUID.randomUUID();
        UUID reader = UUID.randomUUID();

        store.append(holder, 2, sequence -> factory.create(sequence, Instant.EPOCH));
        store.page(reader, 0, 10);
        store.append(UUID.randomUUID(), 0, sequence -> factory.create(sequence, Instant.EPOCH));

        assertThat(store.customers()).containsExactly(holder);
    }
}
