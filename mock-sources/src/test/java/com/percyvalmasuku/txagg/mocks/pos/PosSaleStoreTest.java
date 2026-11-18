package com.percyvalmasuku.txagg.mocks.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The store pages a merchant's sales forward from a sale id. */
class PosSaleStoreTest {

    private final PosRecordFactory factory = new PosRecordFactory(1L);

    @Test
    void anEmptyStoreHoldsNoCustomer() {
        assertThat(new PosSaleStore().customers()).isEmpty();
    }

    @Test
    void customersAreThoseWithSalesOnly() {
        PosSaleStore store = new PosSaleStore();
        UUID holder = UUID.randomUUID();
        UUID reader = UUID.randomUUID();

        store.append(holder, 2, seq -> factory.create(seq, Instant.EPOCH));
        store.after(reader, null, 10);
        store.append(UUID.randomUUID(), 0, seq -> factory.create(seq, Instant.EPOCH));

        assertThat(store.customers()).containsExactly(holder);
    }

    @Test
    void oneSequenceNumbersEveryMerchantsSales() {
        PosSaleStore store = new PosSaleStore();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        store.append(first, 2, seq -> factory.create(seq, Instant.EPOCH));
        store.append(second, 1, seq -> factory.create(seq, Instant.EPOCH));
        store.append(first, 1, seq -> factory.create(seq, Instant.EPOCH));

        assertThat(store.after(first, null, 10).orElseThrow().sales()).extracting(PosSale::saleId)
                .containsExactly("POS-000001", "POS-000002", "POS-000004");
        assertThat(store.after(second, null, 10).orElseThrow().sales()).extracting(PosSale::saleId)
                .containsExactly("POS-000003");
    }

    @Test
    void pagesFollowTheLastSaleAndStopAtTheEnd() {
        PosSaleStore store = new PosSaleStore();
        UUID merchant = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            store.append(merchant, 1, seq -> factory.create(seq, Instant.EPOCH));
            store.append(other, 1, seq -> factory.create(seq, Instant.EPOCH));
        }

        PosSaleStore.Page first = store.after(merchant, null, 3).orElseThrow();
        PosSaleStore.Page second = store.after(merchant, first.sales().getLast().saleId(), 3).orElseThrow();
        PosSaleStore.Page caughtUp = store.after(merchant, second.sales().getLast().saleId(), 3).orElseThrow();

        assertThat(first.sales()).extracting(PosSale::saleId).containsExactly("POS-000001", "POS-000003", "POS-000005");
        assertThat(first.more()).isTrue();
        assertThat(second.sales()).extracting(PosSale::saleId).containsExactly("POS-000007", "POS-000009");
        assertThat(second.more()).isFalse();
        assertThat(caughtUp).isEqualTo(new PosSaleStore.Page(List.of(), false));
        // A page that exactly fills to the end has no more.
        assertThat(store.after(merchant, null, 5).orElseThrow().more()).isFalse();
        assertThat(store.after(merchant, null, 4).orElseThrow().more()).isTrue();
    }

    @Test
    void anUnknownMerchantHasAnEmptyFirstPage() {
        assertThat(new PosSaleStore().after(UUID.randomUUID(), null, 3))
                .contains(new PosSaleStore.Page(List.of(), false));
    }

    @Test
    void aSaleOfAnotherMerchantOrNoSaleIsNoStartingPoint() {
        PosSaleStore store = new PosSaleStore();
        UUID merchant = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        store.append(merchant, 1, seq -> factory.create(seq, Instant.EPOCH));
        store.append(other, 1, seq -> factory.create(seq, Instant.EPOCH));

        assertThat(store.after(merchant, "POS-000002", 10)).isEmpty();
        assertThat(store.after(merchant, "POS-000099", 10)).isEmpty();
        assertThat(store.after(UUID.randomUUID(), "POS-000001", 10)).isEmpty();
    }

    @Test
    void aSaleIdMustBeNew() {
        PosSaleStore store = new PosSaleStore();
        UUID merchant = UUID.randomUUID();
        PosSale same = new PosSale("POS-1", "1.00", "ZAR", "2026-01-01T00:00:00+02:00", "T-0001", "x");
        store.append(merchant, 1, seq -> same);

        assertThatThrownBy(() -> store.append(merchant, 1, seq -> same)).isInstanceOf(IllegalStateException.class);
    }
}
