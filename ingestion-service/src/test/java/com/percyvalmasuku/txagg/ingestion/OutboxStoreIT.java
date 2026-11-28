package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.StoredPage;
import com.percyvalmasuku.txagg.ingestion.application.UnitOutcome;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.application.fakes.PageNumberCardSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.application.fakes.Records;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Outbox rows on real PostgreSQL (Story 1.5): one per newly inserted transaction, in the page's
 * transaction, none for a duplicate or a page that rolls back, each with the {@code traceparent}
 * of the page's store span.
 */
class OutboxStoreIT extends SharedDatabaseContext {

    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);

    private final UUID customer = UUID.randomUUID();

    @Autowired
    private IngestionStore store;

    @Autowired
    private OpenTelemetry openTelemetry;

    private CanonicalTransaction transaction(String id) {
        return new CanonicalTransaction(
                Source.CARD, id, customer, new BigDecimal("12.3400"), "ZAR", Direction.DEBIT,
                Instant.parse("2026-11-15T22:30:00Z"), "Synthetic purchase", "0742", "****1234");
    }

    private UUID claim() {
        UUID holder = UUID.randomUUID();
        assertThat(store.claim(Source.CARD, customer, holder, NOW, NOW.plus(LEASE))).isPresent();
        return holder;
    }

    private int storePage(UUID holder, Optional<String> from, String to, String... ids) {
        List<CanonicalTransaction> page = Arrays.stream(ids).map(this::transaction).toList();
        return store.storePage(Source.CARD, customer, holder, from, to, page, NOW, NOW.plus(LEASE)).inserted();
    }

    private List<Map<String, Object>> outbox() {
        return jdbc.sql("select id, event_id, transaction_id, occurred_at, traceparent, published_at from outbox order by id")
                .query()
                .listOfRows();
    }

    private String cursor() {
        return jdbc.sql("select cursor from source_cursor where source = 'CARD' and customer_id = ?")
                .param(customer)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    @Test
    void aStoredPageNamesItsHighestOutboxIdAndAPageOfDuplicatesNamesNone() {
        UUID holder = claim();
        List<CanonicalTransaction> page = Arrays.stream(new String[] {"C-1", "C-2"}).map(this::transaction).toList();

        StoredPage first = store.storePage(Source.CARD, customer, holder, Optional.empty(), "1:0", page, NOW,
                NOW.plus(LEASE));
        StoredPage again = store.storePage(Source.CARD, customer, holder, Optional.of("1:0"), "2:0", page, NOW,
                NOW.plus(LEASE));

        long highest = jdbc.sql("select max(id) from outbox").query(Long.class).single();
        assertThat(first).isEqualTo(new StoredPage(2, highest));
        assertThat(again).isEqualTo(new StoredPage(0, 0));
    }

    @Test
    void newPageWritesOneOutboxRowPerTransactionWithItsRowsAndCursor() {
        UUID holder = claim();

        int inserted = storePage(holder, Optional.empty(), "1:0", "C-1", "C-2", "C-3");

        assertThat(inserted).isEqualTo(3);
        List<UUID> transactionIds = jdbc.sql("select id from canonical_transaction order by source_txn_id")
                .query(UUID.class)
                .list();
        List<Map<String, Object>> outbox = outbox();
        assertThat(outbox).hasSize(3);
        assertThat(outbox).extracting(row -> (UUID) row.get("transaction_id"))
                .containsExactlyInAnyOrderElementsOf(transactionIds);
        assertThat(outbox).extracting(row -> row.get("event_id")).doesNotHaveDuplicates().doesNotContainNull();
        assertThat(outbox).allSatisfy(row -> {
            assertThat(((Timestamp) row.get("occurred_at")).toInstant()).isEqualTo(NOW);
            assertThat(row.get("published_at")).as("pending").isNull();
        });
        assertThat(cursor()).isEqualTo("1:0");
    }

    @Test
    void reFetchedRecordsWriteNoOutboxRowAndOnlyNewOnesDo() {
        UUID holder = claim();
        storePage(holder, Optional.empty(), "1:0", "C-1", "C-2", "C-3");
        List<Map<String, Object>> first = outbox();

        assertThat(storePage(holder, Optional.of("1:0"), "2:0", "C-1", "C-2", "C-3")).isZero();
        assertThat(outbox()).isEqualTo(first);

        assertThat(storePage(holder, Optional.of("2:0"), "3:0", "C-3", "C-4", "C-4")).isEqualTo(1);
        assertThat(outbox()).hasSize(4);
        assertThat(count("select count(*) from outbox o join canonical_transaction t on t.id = o.transaction_id"
                        + " where t.source_txn_id = 'C-4'"))
                .isEqualTo(1);
    }

    @Test
    void pageThatFailsMidInsertLeavesNoTransactionNoOutboxRowAndTheCursor() throws Exception {
        PageNumberCardSource card = new PageNumberCardSource(3);
        for (String id : List.of("CARD-0", "CARD-1", "CARD-2")) {
            card.append(customer, Records.candidate(Source.CARD, id, NOW.minus(Duration.ofDays(1))));
        }
        FetchSourceForCustomer unit = new FetchSourceForCustomer(
                store, List.of(card), new MutableClock(NOW), LEASE, new RecordingIngestionMetrics());

        UnitOutcome outcome;
        try (var _ = FailingInsert.on(DATABASE, "CARD-1")) {
            outcome = unit.run(Source.CARD, customer);
        }

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.FAILED);
        assertThat(count("select count(*) from canonical_transaction")).isZero();
        assertThat(count("select count(*) from outbox")).isZero();
        assertThat(cursor()).isNull();
    }

    @Test
    void storedOutsideASpanEachRowNamesThePagesStoreSpanARootOfItsOwnTrace() {
        assertThat(Span.current().getSpanContext().isValid()).as("no active span").isFalse();

        storePage(claim(), Optional.empty(), "1:0", "C-1", "C-2");

        assertThat(outbox()).hasSize(2).extracting(row -> (String) row.get("traceparent"))
                .allMatch(traceparent -> traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}"))
                .as("one store span for the page")
                .containsOnly((String) outbox().getFirst().get("traceparent"));
    }

    @Test
    void storedInsideTheIngestSpanEachRowNamesThePagesStoreSpanAChildInTheIngestTrace() {
        UUID holder = claim();
        Span span = openTelemetry.getTracer("outbox-store-it").spanBuilder("ingest").startSpan();
        SpanContext context = span.getSpanContext();
        try (var _ = span.makeCurrent()) {
            storePage(holder, Optional.empty(), "1:0", "C-1", "C-2");
        } finally {
            span.end();
        }

        assertThat(context.isValid()).isTrue();
        List<String> stored = outbox().stream().map(row -> (String) row.get("traceparent")).toList();
        // In the ingest trace, naming the store span rather than the ingest span.
        assertThat(stored).hasSize(2).allSatisfy(traceparent -> assertThat(traceparent)
                .matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
                .startsWith("00-" + context.getTraceId() + "-")
                .doesNotContain("-" + context.getSpanId() + "-"))
                .as("one store span for the page").containsOnly(stored.getFirst());
    }
}
