package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler.PollScheduler;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.cashvoucher.CashVoucherTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft.EftTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.pos.PosTransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.PollRegisteredCustomers;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.UnitOutcome;
import com.percyvalmasuku.txagg.ingestion.application.fakes.FakeSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.application.fakes.Records;
import com.percyvalmasuku.txagg.ingestion.config.IngestionProperties;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The unit of work on real PostgreSQL, driven with each of the four fake sources, one per
 * pagination scheme: the I/O matrix of Story 1.3.
 */
@ExtendWith(OutputCaptureExtension.class)
class FetchSourceForCustomerIT extends SharedDatabaseContext {

    private static final Instant START = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);
    /** What the counts assertions leave out: the outbox id and the failure are checked on their own. */
    private static final String[] COUNTS_ONLY = {"lastOutboxId", "failure"};

    @Autowired
    private IngestionStore store;

    private final MutableClock clock = new MutableClock(START);
    private final UUID customer = UUID.randomUUID();

    static List<FakeSource> fakes() {
        return FakeSource.all(3);
    }

    private FetchSourceForCustomer unit(FakeSource fake) {
        return new FetchSourceForCustomer(store, List.of(fake), clock, LEASE, new RecordingIngestionMetrics());
    }

    private static List<String> ids(Source source, int from, int to) {
        return IntStream.range(from, to).mapToObj(i -> source + "-" + i).toList();
    }

    private void append(FakeSource fake, int from, int to) {
        for (String id : ids(fake.source(), from, to)) {
            fake.append(customer, Records.candidate(fake.source(), id, START.minus(Duration.ofDays(1))));
        }
    }

    private Map<String, UUID> stored(Source source) {
        return jdbc.sql("select source_txn_id, id from canonical_transaction where source = ? and customer_id = ?")
                .param(source.name())
                .param(customer)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getObject(2, UUID.class)))
                .list()
                .stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private String cursor(Source source) {
        return jdbc.sql("select cursor from source_cursor where source = ? and customer_id = ?")
                .param(source.name())
                .param(customer)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private void resetCursor(Source source) {
        jdbc.sql("update source_cursor set cursor = null where source = ? and customer_id = ?")
                .param(source.name())
                .param(customer)
                .update();
    }

    @Autowired
    private IngestionProperties properties;

    @Test
    void theCursorLeaseDefaultsToTwoMinutes() {
        assertThat(properties.cursorLease()).isEqualTo(Duration.ofMinutes(2));
    }

    @Autowired
    private List<TransactionSource> adapters;

    @Autowired
    private ApplicationContext context;

    @Test
    void allFourAdaptersAreTheWiredSourcesAndTheSchedulerIsOff() {
        assertThat(adapters).hasSize(4).hasAtLeastOneElementOfType(CardTransactionSource.class)
                .hasAtLeastOneElementOfType(EftTransactionSource.class)
                .hasAtLeastOneElementOfType(CashVoucherTransactionSource.class)
                .hasAtLeastOneElementOfType(PosTransactionSource.class);
        assertThat(adapters).extracting(TransactionSource::source)
                .containsExactlyInAnyOrder(Source.CARD, Source.EFT, Source.CASH_VOUCHER, Source.POS);
        assertThat(context.getBeansOfType(PollScheduler.class)).isEmpty();
        assertThat(context.getBeansOfType(PollRegisteredCustomers.class)).hasSize(1);
    }

    /** The open wait of {@code application.yaml}; every other test that opens a breaker shortens it. */
    @Test
    void eachSourceBreakerWaitsThirtySecondsOpenBeforeItHalfOpensByItself() {
        CircuitBreakerRegistry breakers = context.getBean(CircuitBreakerRegistry.class);
        for (String name : List.of("card", "eft", "cash-voucher", "pos")) {
            assertThat(breakers.circuitBreaker(name).getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState()
                    .apply(1)).as(name).isEqualTo(Duration.ofSeconds(30).toMillis());
        }
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void recordWithNulInItsDescriptionIsRejectedAndTheCursorAdvances(FakeSource fake) {
        CanonicalCandidate valid = Records.candidate(fake.source(), fake.source() + "-nul", START);
        fake.append(customer,
                Records.candidate(fake.source(), fake.source() + "-0", START),
                new CanonicalCandidate(valid.sourceTxnId(), valid.amount(), valid.currency(), valid.direction(),
                        valid.transactedAt(), valid.localZone(), "Shop\0", valid.mcc(), valid.maskedCardRef()),
                Records.candidate(fake.source(), fake.source() + "-2", START));

        UnitOutcome outcome = unit(fake).run(fake.source(), customer);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 2, 0, 1, 1));
        assertThat(stored(fake.source())).containsOnlyKeys(fake.source() + "-0", fake.source() + "-2");
        assertThat(cursor(fake.source())).isNotNull();
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void reIngestingThreeTimesStoresEachRecordOnceWithTheSameId(FakeSource fake) {
        append(fake, 0, 7);
        FetchSourceForCustomer unit = unit(fake);

        UnitOutcome first = unit.run(fake.source(), customer);
        Map<String, UUID> afterFirst = stored(fake.source());
        for (int run = 2; run <= 3; run++) {
            resetCursor(fake.source());
            UnitOutcome again = unit.run(fake.source(), customer);
            assertThat(again.status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
            assertThat(again.stored()).isZero();
            assertThat(again.duplicates()).isEqualTo(7);
        }

        assertThat(first).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 7, 0, 0, 3));
        assertThat(afterFirst).containsOnlyKeys(ids(fake.source(), 0, 7));
        assertThat(stored(fake.source())).isEqualTo(afterFirst);
        assertThat(count("select count(*) from canonical_transaction")).isEqualTo(7);
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void timestampIsStoredInUtcWhateverTheSourceZone(FakeSource fake) {
        Instant at = Instant.parse("2026-11-15T23:30:00Z");
        fake.append(customer, Records.candidate(fake.source(), "Z-1", at));

        unit(fake).run(fake.source(), customer);

        assertThat(jdbc.sql("select transacted_at from canonical_transaction")
                        .query(java.time.OffsetDateTime.class).single().toInstant())
                .isEqualTo(at);
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void lateArrivalIsStoredOnTheNextRunAndTheCursorOnlyMovesForward(FakeSource fake) {
        append(fake, 0, 4);
        FetchSourceForCustomer unit = unit(fake);
        unit.run(fake.source(), customer);
        String before = cursor(fake.source());

        // Earlier transaction time than everything stored, but later in arrival order.
        fake.append(customer, Records.candidate(fake.source(), fake.source() + "-late", START.minus(Duration.ofDays(30))));
        UnitOutcome outcome = unit.run(fake.source(), customer);

        assertThat(outcome.stored()).isEqualTo(1);
        assertThat(stored(fake.source())).containsKey(fake.source() + "-late").hasSize(5);
        assertThat(cursor(fake.source())).isNotEqualTo(before);
        assertThat(unit.run(fake.source(), customer).pages()).as("nothing left behind the cursor").isZero();
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void badRecordIsSkippedLoggedByIdOnlyAndDoesNotStallTheCursor(FakeSource fake, CapturedOutput output) {
        String badId = fake.source() + "-bad";
        fake.append(customer,
                Records.candidate(fake.source(), fake.source() + "-0", START),
                Records.candidate(fake.source(), badId, START, "10.00", "XYZ"),
                Records.candidate(fake.source(), fake.source() + "-2", START));

        UnitOutcome outcome = unit(fake).run(fake.source(), customer);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 2, 0, 1, 1));
        assertThat(stored(fake.source())).containsOnlyKeys(fake.source() + "-0", fake.source() + "-2");
        assertThat(cursor(fake.source())).isNotNull();

        JsonNode line = logLines(output).stream()
                .filter(json -> badId.equals(json.path("transactionId").asString(null)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no log line for the rejected record"));
        assertThat(line.path("source").asString()).isEqualTo(fake.source().name());
        assertThat(line.path("customerId").asString()).isEqualTo(customer.toString());
        assertThat(line.path("reason").asString()).isEqualTo("UNKNOWN_CURRENCY");
        assertThat(output.getAll()).doesNotContain(Records.SECRET_DESCRIPTION, Records.CARD_REF);
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void secondUnitDoesNotRunWhileTheFirstHoldsTheLease(FakeSource fake) {
        append(fake, 0, 2);
        UUID first = UUID.randomUUID();
        assertThat(store.claim(fake.source(), customer, first, START, START.plus(LEASE))).isPresent();

        clock.advance(LEASE.minusSeconds(1));
        UnitOutcome outcome = unit(fake).run(fake.source(), customer);

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.NOT_CLAIMED);
        assertThat(fake.fetches()).isZero();
        assertThat(count("select count(*) from canonical_transaction")).isZero();
        assertThat(jdbc.sql("select lease_holder from source_cursor").query(UUID.class).single()).isEqualTo(first);
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void unitRunsOnceACrashedUnitsLeaseHasExpired(FakeSource fake) {
        append(fake, 0, 2);
        store.claim(fake.source(), customer, UUID.randomUUID(), START, START.plus(LEASE));

        clock.advance(LEASE.plusSeconds(1));
        UnitOutcome outcome = unit(fake).run(fake.source(), customer);

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
        assertThat(outcome.stored()).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from source_cursor where locked_until is null and lease_holder is null")
                        .query(Long.class).single())
                .as("lease cleared")
                .isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void failureMidPageStoresNothingKeepsTheCursorAndClearsTheLease(FakeSource fake, CapturedOutput output)
            throws Exception {
        append(fake, 0, 3);
        UnitOutcome outcome;
        try (var _ = FailingInsert.on(DATABASE, fake.source() + "-1")) {
            outcome = unit(fake).run(fake.source(), customer);
        }

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.FAILED, 0, 0, 0, 0));
        assertThat(count("select count(*) from canonical_transaction")).isZero();
        assertThat(cursor(fake.source())).isNull();
        assertThat(count("select count(*) from source_cursor where locked_until is null")).isEqualTo(1);

        assertThat(output.getAll()).contains("Ingestion unit failed").doesNotContain(
                Records.SECRET_DESCRIPTION, Records.CARD_REF, "injected store failure");

        assertThat(unit(fake).run(fake.source(), customer).stored()).as("next unit picks up").isEqualTo(3);
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void fetchFailureKeepsTheCursorAfterTheLastCommittedPage(FakeSource fake) {
        append(fake, 0, 5);
        fake.failFromFetch(2);

        UnitOutcome outcome = unit(fake).run(fake.source(), customer);
        String afterFirstPage = cursor(fake.source());

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.FAILED, 3, 0, 0, 1));
        assertThat(afterFirstPage).isNotNull();
        assertThat(count("select count(*) from source_cursor where locked_until is null")).isEqualTo(1);

        fake.heal();
        assertThat(unit(fake).run(fake.source(), customer).stored()).isEqualTo(2);
        assertThat(stored(fake.source())).containsOnlyKeys(ids(fake.source(), 0, 5));
    }

    @Test
    void sameIdFromTwoSourcesIsStoredTwice() {
        List<FakeSource> fakes = FakeSource.all(3);
        FakeSource card = fakes.get(0);
        FakeSource eft = fakes.get(1);
        card.append(customer, Records.candidate(Source.CARD, "T-1", START));
        eft.append(customer, Records.candidate(Source.EFT, "T-1", START));

        unit(card).run(Source.CARD, customer);
        unit(eft).run(Source.EFT, customer);

        assertThat(jdbc.sql("select source from canonical_transaction where source_txn_id = 'T-1' order by source")
                        .query(String.class).list())
                .containsExactly("CARD", "EFT");
    }

    private static List<JsonNode> logLines(CapturedOutput output) {
        return output.getOut().lines()
                .filter(line -> line.startsWith("{"))
                .map(line -> JsonMapper.shared().readTree(line))
                .toList();
    }
}
