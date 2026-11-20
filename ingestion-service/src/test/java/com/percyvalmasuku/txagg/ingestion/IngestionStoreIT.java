package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore.ClaimedCursor;
import com.percyvalmasuku.txagg.ingestion.application.LeaseLostException;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The store on real PostgreSQL: leases, the per-page transaction and deduplication. */
class IngestionStoreIT extends SharedDatabaseContext {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);

    @Autowired
    private IngestionStore store;

    private static CanonicalTransaction transaction(Source source, String id) {
        return new CanonicalTransaction(
                source, id, CUSTOMER, new BigDecimal("1234.5678"), "ZAR", Direction.DEBIT,
                Instant.parse("2026-11-15T22:30:00Z"), "Synthetic purchase", "0742", "****1234");
    }

    private Optional<ClaimedCursor> claim(UUID holder, Instant now) {
        return store.claim(Source.CARD, CUSTOMER, holder, now, now.plus(LEASE));
    }

    private Map<String, Object> cursorRow() {
        return jdbc.sql("select cursor, locked_until, lease_holder from source_cursor where source = 'CARD' and customer_id = ?")
                .param(CUSTOMER)
                .query()
                .singleRow();
    }

    @Test
    void firstClaimInsertsTheCursorRowAndLeasesIt() {
        UUID holder = UUID.randomUUID();

        assertThat(claim(holder, NOW)).contains(new ClaimedCursor(Optional.empty()));

        Map<String, Object> row = cursorRow();
        assertThat(row.get("cursor")).isNull();
        assertThat(row).containsEntry("lease_holder", holder);
        assertThat(instant(row.get("locked_until"))).isEqualTo(NOW.plus(LEASE));
    }

    @Test
    void secondClaimWhileTheLeaseIsHeldUpdatesNoRow() {
        UUID first = UUID.randomUUID();
        claim(first, NOW);

        assertThat(claim(UUID.randomUUID(), NOW.plusSeconds(119))).isEmpty();
        assertThat(cursorRow()).containsEntry("lease_holder", first);
        assertThat(count("select count(*) from source_cursor")).isEqualTo(1);
    }

    @Test
    void expiredLeaseIsClaimedByTheNextUnit() {
        claim(UUID.randomUUID(), NOW);
        UUID next = UUID.randomUUID();

        assertThat(claim(next, NOW.plus(LEASE).plusMillis(1))).isPresent();
        assertThat(cursorRow()).containsEntry("lease_holder", next);
    }

    @Test
    void releaseClearsOnlyTheHoldersOwnLease() {
        UUID crashed = UUID.randomUUID();
        claim(crashed, NOW);
        UUID successor = UUID.randomUUID();
        claim(successor, NOW.plus(LEASE).plusSeconds(1));

        store.release(Source.CARD, CUSTOMER, crashed);
        assertThat(cursorRow()).as("successor's lease kept").containsEntry("lease_holder", successor);

        store.release(Source.CARD, CUSTOMER, successor);
        assertThat(cursorRow().get("lease_holder")).isNull();
        assertThat(cursorRow().get("locked_until")).isNull();
        assertThat(claim(UUID.randomUUID(), NOW)).as("claimable again at once").isPresent();
    }

    @Test
    void pageCommitsRowsCursorAndLeaseExtensionTogether() {
        UUID holder = UUID.randomUUID();
        claim(holder, NOW);
        Instant later = NOW.plusSeconds(30);

        int inserted = store.storePage(Source.CARD, CUSTOMER, holder, Optional.empty(), "1:0",
                List.of(transaction(Source.CARD, "C-1"), transaction(Source.CARD, "C-2")), later, later.plus(LEASE)).inserted();

        assertThat(inserted).isEqualTo(2);
        assertThat(count("select count(*) from canonical_transaction")).isEqualTo(2);
        Map<String, Object> row = cursorRow();
        assertThat(row).containsEntry("cursor", "1:0");
        assertThat(instant(row.get("locked_until"))).isEqualTo(later.plus(LEASE));
    }

    @Test
    void storedRowHoldsTheCanonicalFields() {
        UUID holder = UUID.randomUUID();
        claim(holder, NOW);
        store.storePage(Source.CARD, CUSTOMER, holder, Optional.empty(), "1:0",
                List.of(transaction(Source.CARD, "C-1")), NOW, NOW.plus(LEASE));

        Map<String, Object> row = jdbc.sql("""
                        select id, source, source_txn_id, customer_id, amount, currency, direction,
                               transacted_at, description, mcc, masked_card_ref, ingested_at
                          from canonical_transaction""")
                .query()
                .singleRow();

        assertThat(row.get("id")).isInstanceOf(UUID.class);
        assertThat(row).containsEntry("source", "CARD")
                .containsEntry("source_txn_id", "C-1")
                .containsEntry("customer_id", CUSTOMER)
                .containsEntry("amount", new BigDecimal("1234.5678"))
                .containsEntry("currency", "ZAR")
                .containsEntry("direction", "DEBIT")
                .containsEntry("description", "Synthetic purchase")
                .containsEntry("mcc", "0742")
                .containsEntry("masked_card_ref", "****1234");
        assertThat(instant(row.get("transacted_at")))
                .isEqualTo(Instant.parse("2026-11-15T22:30:00Z"));
        assertThat(instant(row.get("ingested_at"))).isEqualTo(NOW);
    }

    @Test
    void sameRecordAgainKeepsTheFirstRowAndItsId() {
        UUID holder = UUID.randomUUID();
        claim(holder, NOW);
        store.storePage(Source.CARD, CUSTOMER, holder, Optional.empty(), "1:0",
                List.of(transaction(Source.CARD, "C-1")), NOW, NOW.plus(LEASE));
        UUID id = jdbc.sql("select id from canonical_transaction").query(UUID.class).single();

        int inserted = store.storePage(Source.CARD, CUSTOMER, holder, Optional.of("1:0"), "2:0",
                List.of(transaction(Source.CARD, "C-1"), transaction(Source.CARD, "C-1")), NOW, NOW.plus(LEASE)).inserted();

        assertThat(inserted).isZero();
        assertThat(jdbc.sql("select id from canonical_transaction").query(UUID.class).list()).containsExactly(id);
    }

    @Test
    void sameIdFromTwoSourcesIsTwoTransactions() {
        UUID holder = UUID.randomUUID();
        store.claim(Source.CARD, CUSTOMER, holder, NOW, NOW.plus(LEASE));
        store.claim(Source.EFT, CUSTOMER, holder, NOW, NOW.plus(LEASE));

        store.storePage(Source.CARD, CUSTOMER, holder, Optional.empty(), "1:0",
                List.of(transaction(Source.CARD, "T-1")), NOW, NOW.plus(LEASE));
        store.storePage(Source.EFT, CUSTOMER, holder, Optional.empty(), "token",
                List.of(transaction(Source.EFT, "T-1")), NOW, NOW.plus(LEASE));

        assertThat(count("select count(*) from canonical_transaction where source_txn_id = 'T-1'")).isEqualTo(2);
    }

    @Test
    void cursorCompareAndSetFailureRollsBackThePage() {
        UUID holder = UUID.randomUUID();
        claim(holder, NOW);

        Optional<String> stale = Optional.of("not-the-cursor");
        List<CanonicalTransaction> page = List.of(transaction(Source.CARD, "C-1"));
        Instant until = NOW.plus(LEASE);

        assertThatThrownBy(() -> store.storePage(Source.CARD, CUSTOMER, holder, stale, "1:0", page, NOW, until))
                .isInstanceOf(LeaseLostException.class);

        assertThat(count("select count(*) from canonical_transaction")).isZero();
        assertThat(cursorRow().get("cursor")).isNull();
    }

    @Test
    void aUnitThatLostItsLeaseCannotStoreAPage() {
        UUID crashed = UUID.randomUUID();
        claim(crashed, NOW);
        claim(UUID.randomUUID(), NOW.plus(LEASE).plusSeconds(1));

        List<CanonicalTransaction> page = List.of(transaction(Source.CARD, "C-1"));
        Instant until = NOW.plus(LEASE);

        assertThatThrownBy(() -> store.storePage(Source.CARD, CUSTOMER, crashed, Optional.empty(), "1:0", page, NOW, until))
                .isInstanceOf(LeaseLostException.class);

        assertThat(count("select count(*) from canonical_transaction")).isZero();
        assertThat(cursorRow().get("cursor")).isNull();
    }

    @Test
    void failureMidPageLeavesNeitherRowsNorCursor() throws Exception {
        UUID holder = UUID.randomUUID();
        claim(holder, NOW);

        List<CanonicalTransaction> page = List.of(transaction(Source.CARD, "C-1"), transaction(Source.CARD, "C-2"));
        Instant until = NOW.plus(LEASE);

        try (var _ = FailingInsert.on(DATABASE, "C-2")) {
            assertThatThrownBy(() -> store.storePage(Source.CARD, CUSTOMER, holder, Optional.empty(), "1:0", page, NOW,
                            until))
                    .isInstanceOf(RuntimeException.class);
        }

        assertThat(count("select count(*) from canonical_transaction")).isZero();
        assertThat(cursorRow().get("cursor")).isNull();
    }

    private static Instant instant(Object timestamp) {
        return ((Timestamp) timestamp).toInstant();
    }
}
