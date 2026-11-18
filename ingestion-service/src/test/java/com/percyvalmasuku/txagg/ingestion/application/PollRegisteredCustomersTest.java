package com.percyvalmasuku.txagg.ingestion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.fakes.FakeSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemoryIngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.application.fakes.OpaqueTokenEftSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.PageNumberCardSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.application.fakes.Records;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.io.UncheckedIOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class PollRegisteredCustomersTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
    private static final Instant START = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);

    private final InMemoryIngestionStore store = new InMemoryIngestionStore();
    private final MutableClock clock = new MutableClock(START);
    private final FakeSource card = new PageNumberCardSource(2);
    private final FakeSource eft = new OpaqueTokenEftSource(2);

    private PollRegisteredCustomers poll(List<Source> polled, TransactionSource... wired) {
        return new PollRegisteredCustomers(
                store, new FetchSourceForCustomer(
                        store, List.of(wired), clock, LEASE, new RecordingIngestionMetrics()), polled);
    }

    private static void append(FakeSource fake, UUID customer, String prefix, int count) {
        IntStream.range(0, count).forEach(i -> fake.append(
                customer, Records.candidate(fake.source(), fake.source() + "-" + prefix + "-" + i, START)));
    }

    private List<String> storedIds(Source source, UUID customer) {
        return store.transactions().stream()
                .filter(t -> t.source() == source && t.customerId().equals(customer))
                .map(CanonicalTransaction::sourceTxnId)
                .toList();
    }

    @Test
    void runsTheUnitForEveryRegisteredCustomerAndEveryWiredSource() {
        store.register(ALICE, BOB);
        append(card, ALICE, "a", 3);
        append(card, BOB, "b", 1);
        append(eft, ALICE, "a", 2);
        append(eft, BOB, "b", 4);

        PollRegisteredCustomers.Round round = poll(List.of(Source.CARD, Source.EFT), card, eft).poll();

        assertThat(round).isEqualTo(new PollRegisteredCustomers.Round(4, 4, 0, 0, 10, 0));
        assertThat(storedIds(Source.CARD, ALICE)).hasSize(3);
        assertThat(storedIds(Source.CARD, BOB)).hasSize(1);
        assertThat(storedIds(Source.EFT, ALICE)).hasSize(2);
        assertThat(storedIds(Source.EFT, BOB)).hasSize(4);
    }

    @Test
    void nextRoundStoresOnlyTheNewRecords() {
        store.register(ALICE);
        append(card, ALICE, "first", 3);
        PollRegisteredCustomers poll = poll(List.of(Source.CARD), card);
        poll.poll();

        append(card, ALICE, "second", 2);
        PollRegisteredCustomers.Round round = poll.poll();

        assertThat(round.stored()).isEqualTo(2);
        assertThat(store.transactions()).hasSize(5);
    }

    @Test
    void aFailingUnitDoesNotStopTheOthers() {
        store.register(ALICE, BOB);
        append(card, ALICE, "a", 2);
        append(card, BOB, "b", 2);
        append(eft, ALICE, "a", 2);
        eft.failFromFetch(1);

        PollRegisteredCustomers.Round round = poll(List.of(Source.EFT, Source.CARD), card, eft).poll();

        assertThat(round).isEqualTo(new PollRegisteredCustomers.Round(4, 2, 2, 0, 4, 0));
        assertThat(storedIds(Source.CARD, ALICE)).hasSize(2);
        assertThat(storedIds(Source.CARD, BOB)).hasSize(2);
        assertThat(storedIds(Source.EFT, ALICE)).isEmpty();
    }

    @Test
    void aThrowingUnitDoesNotStopTheOthers() {
        store.register(ALICE, BOB);
        append(card, ALICE, "a", 1);
        append(card, BOB, "b", 1);

        // POS has no adapter: the unit throws for it, before and after the card units.
        PollRegisteredCustomers.Round round = poll(List.of(Source.POS, Source.CARD), card).poll();

        assertThat(round).isEqualTo(new PollRegisteredCustomers.Round(4, 2, 2, 0, 2, 0));
        assertThat(store.transactions()).hasSize(2);
    }

    @Test
    void aSlowFailingSourceLeavesTheCursorUnchanged() {
        store.register(ALICE);
        append(card, ALICE, "first", 3);
        TimingOutSource slow = new TimingOutSource(card);
        PollRegisteredCustomers poll = poll(List.of(Source.CARD), slow);
        poll.poll();
        String before = store.cursor(Source.CARD, ALICE).cursor();

        append(card, ALICE, "second", 2);
        slow.timeOut = true;
        PollRegisteredCustomers.Round round = poll.poll();

        assertThat(round).isEqualTo(new PollRegisteredCustomers.Round(1, 0, 1, 0, 0, 0));
        assertThat(store.cursor(Source.CARD, ALICE).cursor()).isEqualTo(before);
        assertThat(store.cursor(Source.CARD, ALICE).lockedUntil()).as("lease cleared").isNull();
        assertThat(store.transactions()).hasSize(3);

        slow.timeOut = false;
        assertThat(poll.poll().stored()).as("next round picks up").isEqualTo(2);
    }

    @Test
    void aRegistryThatCannotBeReadEndsTheRoundAndTheNextRoundRuns() {
        store.register(ALICE);
        append(card, ALICE, "a", 2);
        PollRegisteredCustomers poll = poll(List.of(Source.CARD), card);
        store.failNextRegistryRead();

        assertThat(poll.poll().units()).isZero();
        assertThat(card.fetches()).isZero();

        assertThat(poll.poll().stored()).isEqualTo(2);
    }

    @Test
    void logLinesCarrySourceAndCustomerIdOnly(CapturedOutput output) {
        store.register(ALICE);
        append(card, ALICE, "a", 1);
        eft.failFromFetch(1);

        // CARD stores, EFT fails, POS has no adapter and throws.
        PollRegisteredCustomers.Round round = poll(List.of(Source.CARD, Source.EFT, Source.POS), card, eft).poll();
        assertThat(round).isEqualTo(new PollRegisteredCustomers.Round(3, 1, 2, 0, 1, 0));

        List<String> lines = output.getAll().lines()
                .filter(line -> line.contains(PollRegisteredCustomers.class.getName()))
                .filter(line -> line.contains("Ingestion unit"))
                .toList();
        assertThat(lines).hasSize(3);
        for (Source source : List.of(Source.CARD, Source.EFT, Source.POS)) {
            assertThat(lines).anyMatch(line -> line.contains("source=\"" + source + "\"")
                    && line.contains("customerId=\"" + ALICE + "\""));
        }
        assertThat(output.getAll()).doesNotContain(
                Records.SECRET_DESCRIPTION,
                Records.CARD_REF,
                "is down",
                "no TransactionSource adapter");
    }

    @Test
    void aSourcesRoundRunsTheUnitForEveryRegisteredCustomerOfThatSourceOnly() {
        store.register(ALICE, BOB);
        append(card, ALICE, "a", 3);
        append(card, BOB, "b", 1);
        append(eft, ALICE, "a", 2);

        PollRegisteredCustomers poll = poll(List.of(Source.CARD, Source.EFT), card, eft);
        PollRegisteredCustomers.Round round = poll.poll(Source.CARD);

        assertThat(round).isEqualTo(new PollRegisteredCustomers.Round(2, 2, 0, 0, 4, 0));
        assertThat(eft.fetches()).isZero();
        assertThat(storedIds(Source.CARD, ALICE)).hasSize(3);
        assertThat(storedIds(Source.CARD, BOB)).hasSize(1);
        assertThat(poll.poll(Source.EFT)).isEqualTo(new PollRegisteredCustomers.Round(2, 2, 0, 0, 2, 0));
    }

    @Test
    void aFailingSourcesRoundLeavesItsCursorsAndTheOtherSourcesRound() {
        store.register(ALICE);
        append(card, ALICE, "a", 2);
        append(eft, ALICE, "a", 2);
        eft.failFromFetch(1);
        PollRegisteredCustomers poll = poll(List.of(Source.CARD, Source.EFT), card, eft);

        assertThat(poll.poll(Source.EFT)).isEqualTo(new PollRegisteredCustomers.Round(1, 0, 1, 0, 0, 0));
        assertThat(store.cursor(Source.EFT, ALICE).cursor()).isNull();
        assertThat(poll.poll(Source.CARD)).isEqualTo(new PollRegisteredCustomers.Round(1, 1, 0, 0, 2, 0));
    }

    @Test
    void aSourcesRoundEndsWhenTheRegistryCannotBeRead() {
        store.register(ALICE);
        append(card, ALICE, "a", 2);
        PollRegisteredCustomers poll = poll(List.of(Source.CARD), card);
        store.failNextRegistryRead();

        assertThat(poll.poll(Source.CARD).units()).isZero();
        assertThat(poll.poll(Source.CARD).stored()).isEqualTo(2);
    }

    @Test
    void anInterruptedRoundRunsNoFurtherUnit() {
        store.register(ALICE, BOB);
        append(card, ALICE, "a", 1);
        append(card, BOB, "b", 1);
        PollRegisteredCustomers poll = poll(List.of(Source.CARD), card);

        Thread.currentThread().interrupt();
        try {
            assertThat(poll.poll(Source.CARD).units()).isZero();
            assertThat(poll.poll().units()).isZero();
        } finally {
            Thread.interrupted();
        }
        assertThat(card.fetches()).isZero();
        assertThat(poll.poll(Source.CARD).units()).as("runs again once no longer interrupted").isEqualTo(2);
    }

    @Test
    void theWiredSourcesAreListedInTheirPollingOrder() {
        assertThat(poll(List.of(Source.EFT, Source.CARD), card, eft).sources())
                .containsExactly(Source.EFT, Source.CARD);
    }

    @Test
    void noRegisteredCustomerMeansNoUnit() {
        PollRegisteredCustomers.Round round = poll(List.of(Source.CARD), card).poll();

        assertThat(round.units()).isZero();
        assertThat(card.fetches()).isZero();
    }

    /** A source whose calls time out on demand, as the card adapter's do past its response timeout. */
    private static final class TimingOutSource implements TransactionSource {

        private final TransactionSource delegate;
        volatile boolean timeOut;

        TimingOutSource(TransactionSource delegate) {
            this.delegate = delegate;
        }

        @Override
        public Source source() {
            return delegate.source();
        }

        @Override
        public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
            if (timeOut) {
                throw new UncheckedIOException(new HttpTimeoutException("request timed out"));
            }
            return delegate.fetchPage(customerId, cursor);
        }
    }
}
