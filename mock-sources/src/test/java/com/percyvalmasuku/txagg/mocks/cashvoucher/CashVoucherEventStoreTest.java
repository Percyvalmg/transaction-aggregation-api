package com.percyvalmasuku.txagg.mocks.cashvoucher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The store reads a customer's events forward from a source-wide {@code seq}. */
class CashVoucherEventStoreTest {

    private final CashVoucherRecordFactory factory = new CashVoucherRecordFactory(1L);

    @Test
    void anEmptyStoreHoldsNoCustomer() {
        assertThat(new CashVoucherEventStore().customers()).isEmpty();
    }

    @Test
    void customersAreThoseWithEventsOnly() {
        CashVoucherEventStore store = new CashVoucherEventStore();
        UUID holder = UUID.randomUUID();
        UUID reader = UUID.randomUUID();

        store.append(holder, 2, seq -> factory.create(seq, Instant.EPOCH));
        store.after(reader, 0, 10);
        store.append(UUID.randomUUID(), 0, seq -> factory.create(seq, Instant.EPOCH));

        assertThat(store.customers()).containsExactly(holder);
    }

    @Test
    void oneSeqNumbersEveryCustomersEvents() {
        CashVoucherEventStore store = new CashVoucherEventStore();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        store.append(first, 2, seq -> factory.create(seq, Instant.EPOCH));
        store.append(second, 1, seq -> factory.create(seq, Instant.EPOCH));
        store.append(first, 1, seq -> factory.create(seq, Instant.EPOCH));

        CashVoucherEventStore.Batch firsts = store.after(first, 0, 10);
        assertThat(firsts.events()).extracting(CashVoucherEvent::voucherEventId)
                .containsExactly("CV-00000001", "CV-00000002", "CV-00000004");
        assertThat(firsts.events()).extracting(CashVoucherEvent::seq).containsExactly(1L, 2L, 4L);
        assertThat(firsts.lastSeq()).isEqualTo(4);
        assertThat(store.after(second, 0, 10).events()).extracting(CashVoucherEvent::voucherEventId)
                .containsExactly("CV-00000003");
    }

    @Test
    void batchesFollowSeqAndStopAtTheEnd() {
        CashVoucherEventStore store = new CashVoucherEventStore();
        UUID customer = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            store.append(customer, 1, seq -> factory.create(seq, Instant.EPOCH));
            store.append(other, 1, seq -> factory.create(seq, Instant.EPOCH));
        }

        CashVoucherEventStore.Batch first = store.after(customer, 0, 3);
        CashVoucherEventStore.Batch second = store.after(customer, first.lastSeq(), 3);
        CashVoucherEventStore.Batch caughtUp = store.after(customer, second.lastSeq(), 3);

        assertThat(first.events()).extracting(CashVoucherEvent::seq).containsExactly(1L, 3L, 5L);
        assertThat(first.lastSeq()).isEqualTo(5);
        assertThat(second.events()).extracting(CashVoucherEvent::seq).containsExactly(7L, 9L);
        assertThat(second.lastSeq()).isEqualTo(9);
        assertThat(caughtUp).isEqualTo(new CashVoucherEventStore.Batch(List.of(), 9));
        // A seq between two of the customer's events, or another customer's seq, still reads forward.
        assertThat(store.after(customer, 4, 10).events()).extracting(CashVoucherEvent::seq)
                .containsExactly(5L, 7L, 9L);
        assertThat(store.after(UUID.randomUUID(), 0, 3)).isEqualTo(new CashVoucherEventStore.Batch(List.of(), 0));
    }

    @Test
    void aSeqPastTheEndIsAnEmptyBatchEchoingIt() {
        CashVoucherEventStore store = new CashVoucherEventStore();
        UUID customer = UUID.randomUUID();
        store.append(customer, 2, seq -> factory.create(seq, Instant.EPOCH));

        assertThat(store.after(customer, 1_000, 10)).isEqualTo(new CashVoucherEventStore.Batch(List.of(), 1_000));
        assertThat(store.after(customer, Long.MAX_VALUE, 500))
                .isEqualTo(new CashVoucherEventStore.Batch(List.of(), Long.MAX_VALUE));
    }

    @Test
    void anEventMustCarryItsSeq() {
        CashVoucherEventStore store = new CashVoucherEventStore();
        CashVoucherEvent wrong = new CashVoucherEvent(
                "CV-1", 99, new BigDecimal("1.00"), "ZAR", CashVoucherEvent.EventType.ISSUED, 0, "x");

        UUID customer = UUID.randomUUID();

        assertThatThrownBy(() -> store.append(customer, 1, seq -> wrong))
                .isInstanceOf(IllegalStateException.class);
    }
}
