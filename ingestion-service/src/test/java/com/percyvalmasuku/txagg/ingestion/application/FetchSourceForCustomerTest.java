package com.percyvalmasuku.txagg.ingestion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.ingestion.application.fakes.FakeSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemoryIngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.application.fakes.PageNumberCardSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics.PageCommitted;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics.UnitFailed;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics.UnitSucceeded;
import com.percyvalmasuku.txagg.ingestion.application.fakes.Records;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class FetchSourceForCustomerTest {

    private static final UUID CUSTOMER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final Instant START = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);
    /** What the counts assertions leave out: the outbox id and the failure are checked on their own. */
    private static final String[] COUNTS_ONLY = {"lastOutboxId", "failure"};

    private final InMemoryIngestionStore store = new InMemoryIngestionStore();
    private final MutableClock clock = new MutableClock(START);
    private final RecordingIngestionMetrics metrics = new RecordingIngestionMetrics();

    static List<FakeSource> fakes() {
        return FakeSource.all(2);
    }

    private FetchSourceForCustomer useCase(TransactionSource... sources) {
        return new FetchSourceForCustomer(store, List.of(sources), clock, LEASE, metrics);
    }

    private static void appendRecords(FakeSource fake, int from, int count) {
        IntStream.range(from, from + count).forEach(i -> fake.append(
                CUSTOMER, Records.candidate(fake.source(), fake.source() + "-" + i, START.minusSeconds(i))));
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void readsPageAfterPageUntilAnEmptyPage(FakeSource fake) {
        appendRecords(fake, 0, 5);

        UnitOutcome outcome = useCase(fake).run(fake.source(), CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 5, 0, 0, 3));
        assertThat(outcome.lastOutboxId()).as("highest outbox id of the committed pages").isEqualTo(5);
        assertThat(outcome.failureCause()).isEmpty();
        assertThat(store.transactions()).extracting(CanonicalTransaction::sourceTxnId)
                .containsExactly(IntStream.range(0, 5).mapToObj(i -> fake.source() + "-" + i).toArray(String[]::new));
        assertThat(fake.fetches()).isEqualTo(4);
        assertThat(store.cursor(fake.source(), CUSTOMER).lockedUntil()).as("lease cleared").isNull();
    }

    @ParameterizedTest
    @MethodSource("fakes")
    void nextRunReadsOnlyNewRecords(FakeSource fake) {
        appendRecords(fake, 0, 3);
        FetchSourceForCustomer unit = useCase(fake);
        unit.run(fake.source(), CUSTOMER);

        appendRecords(fake, 3, 2);
        UnitOutcome outcome = unit.run(fake.source(), CUSTOMER);

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
        assertThat(outcome.stored()).isEqualTo(2);
        assertThat(outcome.duplicates()).isZero();
        assertThat(store.transactions()).hasSize(5);
    }

    @Test
    void emptySourceWritesNothingAndSucceeds() {
        FakeSource fake = new PageNumberCardSource(2);

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 0, 0, 0, 0));
        assertThat(store.transactions()).isEmpty();
        assertThat(store.cursor(Source.CARD, CUSTOMER)).isEqualTo(new InMemoryIngestionStore.Cursor(null, null, null));
    }

    @Test
    void fetchFailureEndsFailedKeepsCommittedPagesAndReleasesTheLease() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 5);
        fake.failFromFetch(2);

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.FAILED, 2, 0, 0, 1));
        assertThat(outcome.lastOutboxId()).as("the page committed before the failure").isEqualTo(2);
        assertThat(outcome.failureCause()).as("the fetch's exception").isPresent();
        assertThat(store.transactions()).hasSize(2);
        assertThat(store.cursor(Source.CARD, CUSTOMER)).isEqualTo(new InMemoryIngestionStore.Cursor("1:0", null, null));
        assertThat(store.releases()).isEqualTo(1);
    }

    @Test
    void storeFailureEndsFailedWithTheCursorUnchanged() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 2);
        store.failNextStore();

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.FAILED);
        assertThat(store.transactions()).isEmpty();
        assertThat(store.cursor(Source.CARD, CUSTOMER)).isEqualTo(new InMemoryIngestionStore.Cursor(null, null, null));
        assertThat(store.releases()).isEqualTo(1);
    }

    @Test
    void rejectedRecordsAreCountedAndTheCursorMovesPastThem() {
        FakeSource fake = new PageNumberCardSource(3);
        fake.append(CUSTOMER,
                Records.candidate(Source.CARD, "C-1", START),
                new CanonicalCandidate(null, "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, null),
                Records.candidate(Source.CARD, "C-3", START, "0", "ZAR"),
                Records.candidate(Source.CARD, "C-4", START, "10", "XYZ"),
                Records.candidate(Source.CARD, "C-5", START));

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 2, 0, 3, 2));
        assertThat(store.transactions()).extracting(CanonicalTransaction::sourceTxnId).containsExactly("C-1", "C-5");
        assertThat(store.cursor(Source.CARD, CUSTOMER).cursor()).isEqualTo("1:2");
    }

    @Test
    void aPageOfOnlyRejectedRecordsStillAdvancesTheCursor() {
        FakeSource fake = new PageNumberCardSource(2);
        fake.append(CUSTOMER,
                Records.candidate(Source.CARD, "C-1", START, "-1", "ZAR"),
                Records.candidate(Source.CARD, "C-2", START, "1.00001", "ZAR"));

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 0, 0, 2, 1));
        assertThat(store.cursor(Source.CARD, CUSTOMER).cursor()).isEqualTo("1:0");
    }

    @Test
    void anotherUnitHoldingTheLeaseMeansThisUnitDoesNotRun() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 2);
        UUID other = UUID.randomUUID();
        store.setCursor(Source.CARD, CUSTOMER, new InMemoryIngestionStore.Cursor(null, START.plusSeconds(60), other));

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.NOT_CLAIMED, 0, 0, 0, 0));
        assertThat(fake.fetches()).isZero();
        assertThat(store.releases()).as("not claimed, so nothing to release").isZero();
        assertThat(store.cursor(Source.CARD, CUSTOMER).leaseHolder()).isEqualTo(other);
    }

    @Test
    void anExpiredLeaseIsClaimed() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 2);
        store.setCursor(Source.CARD, CUSTOMER,
                new InMemoryIngestionStore.Cursor(null, START.plusSeconds(60), UUID.randomUUID()));
        clock.advance(Duration.ofSeconds(61));

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
        assertThat(outcome.stored()).isEqualTo(2);
    }

    @Test
    void reRunFromTheStartCountsDuplicates() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 3);
        FetchSourceForCustomer unit = useCase(fake);
        unit.run(Source.CARD, CUSTOMER);
        store.setCursor(Source.CARD, CUSTOMER, new InMemoryIngestionStore.Cursor(null, null, null));

        UnitOutcome outcome = unit.run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 0, 3, 0, 2));
        assertThat(store.transactions()).hasSize(3);
        // Ingested counts rows newly stored, not records accepted: the re-fetched pages count nothing.
        assertThat(metrics.calls().subList(3, metrics.calls().size())).containsExactly(
                new PageCommitted(Source.CARD, 0, 0),
                new PageCommitted(Source.CARD, 0, 0),
                new UnitSucceeded(Source.CARD));
    }

    @Test
    void aSourceThatDoesNotMoveItsCursorFailsTheUnit() {
        TransactionSource stuck = new TransactionSource() {
            @Override
            public Source source() {
                return Source.EFT;
            }

            @Override
            public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
                return SourcePage.of(List.of(Records.candidate(Source.EFT, "E-1", START)), "same");
            }
        };

        UnitOutcome outcome = useCase(stuck).run(Source.EFT, CUSTOMER);

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.FAILED);
        assertThat(outcome.pages()).isEqualTo(1);
        assertThat(store.cursor(Source.EFT, CUSTOMER).lockedUntil()).isNull();
    }

    @Test
    void eachPageExtendsTheLease() {
        FakeSource fake = new PageNumberCardSource(1);
        appendRecords(fake, 0, 1);
        TransactionSource slow = new TransactionSource() {
            @Override
            public Source source() {
                return Source.CARD;
            }

            @Override
            public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
                clock.advance(Duration.ofSeconds(30));
                SourcePage page = fake.fetchPage(customerId, cursor);
                if (page.isEmpty()) {
                    assertThat(store.cursor(Source.CARD, CUSTOMER).lockedUntil())
                            .isEqualTo(START.plusSeconds(30).plus(LEASE));
                }
                return page;
            }
        };

        assertThat(useCase(slow).run(Source.CARD, CUSTOMER).status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
    }

    @Test
    void aFailingReleaseStillReturnsTheOutcome() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 3);
        store.failNextRelease();

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 3, 0, 0, 2));
        assertThat(store.releases()).isEqualTo(1);
    }

    @Test
    void aFailingClaimEndsFailedWithoutFetchingOrReleasing() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 2);
        store.failNextClaim();

        UnitOutcome outcome = useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(outcome).usingRecursiveComparison().ignoringFields(COUNTS_ONLY).isEqualTo(new UnitOutcome(UnitOutcome.Status.FAILED, 0, 0, 0, 0));
        assertThat(fake.fetches()).isZero();
        assertThat(store.releases()).isZero();
    }

    @Test
    void metricsOfASuccessfulUnitCountEachCommittedPageThenTheSuccess() {
        FakeSource fake = new PageNumberCardSource(3);
        fake.append(CUSTOMER,
                Records.candidate(Source.CARD, "C-1", START),
                Records.candidate(Source.CARD, "C-2", START),
                Records.candidate(Source.CARD, "C-3", START, "-1", "ZAR"),
                Records.candidate(Source.CARD, "C-4", START),
                Records.candidate(Source.CARD, "C-5", START),
                Records.candidate(Source.CARD, "C-6", START));

        useCase(fake).run(Source.CARD, CUSTOMER);

        // Two pages, five stored, one rejected.
        assertThat(metrics.calls()).containsExactly(
                new PageCommitted(Source.CARD, 2, 1),
                new PageCommitted(Source.CARD, 3, 0),
                new UnitSucceeded(Source.CARD));
    }

    @Test
    void metricsOfAFetchFailureKeepThePagesCommittedBefore() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 5);
        fake.failFromFetch(2);

        useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(metrics.calls()).containsExactly(
                new PageCommitted(Source.CARD, 2, 0),
                new UnitFailed(Source.CARD, IllegalStateException.class));
    }

    @Test
    void metricsOfAStoreFailureDoNotCountThatPage() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 2);
        store.failNextStore();

        useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(metrics.calls()).containsExactly(new UnitFailed(Source.CARD, IllegalStateException.class));
    }

    @Test
    void metricsOfAFailedClaimCountAFailure() {
        FakeSource fake = new PageNumberCardSource(2);
        store.failNextClaim();

        useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(metrics.calls()).containsExactly(new UnitFailed(Source.CARD, IllegalStateException.class));
    }

    @Test
    void metricsOfAnUnclaimedUnitCountNothing() {
        FakeSource fake = new PageNumberCardSource(2);
        appendRecords(fake, 0, 2);
        store.setCursor(Source.CARD, CUSTOMER,
                new InMemoryIngestionStore.Cursor(null, START.plusSeconds(60), UUID.randomUUID()));

        useCase(fake).run(Source.CARD, CUSTOMER);

        assertThat(metrics.calls()).isEmpty();
    }

    @Test
    void metricsReceiveTheExceptionThatFailedTheFetchSoTheAdapterCanClassifyIt() {
        class Refused extends RuntimeException {
            Refused() {
                super("refused");
            }
        }
        TransactionSource refusing = new TransactionSource() {
            @Override
            public Source source() {
                return Source.POS;
            }

            @Override
            public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
                throw new Refused();
            }
        };

        useCase(refusing).run(Source.POS, CUSTOMER);

        assertThat(metrics.calls()).containsExactly(new UnitFailed(Source.POS, Refused.class));
    }

    @Test
    void unknownSourceIsAProgrammingError() {
        FetchSourceForCustomer unit = useCase();
        assertThatThrownBy(() -> unit.run(Source.POS, CUSTOMER)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void twoAdaptersForOneSourceAreRefused() {
        FakeSource one = new PageNumberCardSource(1);
        FakeSource two = new PageNumberCardSource(2);
        assertThatThrownBy(() -> useCase(one, two)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aPageWithRecordsMustNameTheNextCursor() {
        List<CanonicalCandidate> records = List.of(Records.candidate(Source.POS, "P-1", START));
        Optional<String> noCursor = Optional.empty();
        assertThatThrownBy(() -> new SourcePage(records, noCursor)).isInstanceOf(IllegalArgumentException.class);
    }
}
