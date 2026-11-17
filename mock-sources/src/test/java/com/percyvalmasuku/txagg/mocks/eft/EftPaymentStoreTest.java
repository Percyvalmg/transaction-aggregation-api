package com.percyvalmasuku.txagg.mocks.eft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The store pages a customer's records by position and names only customers holding records. */
class EftPaymentStoreTest {

    private final EftRecordFactory factory = new EftRecordFactory(1L);

    @Test
    void anEmptyStoreHoldsNoCustomer() {
        assertThat(new EftPaymentStore().customers()).isEmpty();
    }

    @Test
    void customersAreThoseWithRecordsOnly() {
        EftPaymentStore store = new EftPaymentStore();
        UUID holder = UUID.randomUUID();
        UUID reader = UUID.randomUUID();

        store.append(holder, 2, sequence -> factory.create(sequence, Instant.EPOCH));
        store.after(reader, 0, 10);
        store.append(UUID.randomUUID(), 0, sequence -> factory.create(sequence, Instant.EPOCH));

        assertThat(store.customers()).containsExactly(holder);
    }

    @Test
    void oneSequenceNumbersEveryCustomersRecords() {
        EftPaymentStore store = new EftPaymentStore();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        store.append(first, 2, sequence -> factory.create(sequence, Instant.EPOCH));
        store.append(second, 1, sequence -> factory.create(sequence, Instant.EPOCH));
        store.append(first, 1, sequence -> factory.create(sequence, Instant.EPOCH));

        assertThat(store.after(first, 0, 10).items()).extracting(EftPayment::paymentId)
                .containsExactly("EFT-00000001", "EFT-00000002", "EFT-00000004");
        assertThat(store.after(second, 0, 10).items()).extracting(EftPayment::paymentId)
                .containsExactly("EFT-00000003");
    }

    @Test
    void batchesFollowPositionsAndStopAtTheEnd() {
        EftPaymentStore store = new EftPaymentStore();
        UUID customer = UUID.randomUUID();
        store.append(customer, 5, sequence -> factory.create(sequence, Instant.EPOCH));

        EftPaymentStore.Batch first = store.after(customer, 0, 3);
        EftPaymentStore.Batch second = store.after(customer, first.end(), 3);
        EftPaymentStore.Batch caughtUp = store.after(customer, second.end(), 3);

        assertThat(first.items()).hasSize(3);
        assertThat(first.end()).isEqualTo(3);
        assertThat(second.items()).hasSize(2);
        assertThat(second.end()).isEqualTo(5);
        assertThat(caughtUp.items()).isEmpty();
        assertThat(caughtUp.end()).isEqualTo(5);
        assertThat(store.after(UUID.randomUUID(), 0, 3)).isEqualTo(new EftPaymentStore.Batch(List.of(), 0));
    }

    @Test
    void aPositionPastTheEndIsRefused() {
        EftPaymentStore store = new EftPaymentStore();
        UUID customer = UUID.randomUUID();
        store.append(customer, 2, sequence -> factory.create(sequence, Instant.EPOCH));

        assertThatThrownBy(() -> store.after(customer, 3, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.after(customer, -1, 10)).isInstanceOf(IllegalArgumentException.class);
    }
}
