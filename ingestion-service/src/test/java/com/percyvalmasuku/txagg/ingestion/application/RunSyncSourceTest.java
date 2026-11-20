package com.percyvalmasuku.txagg.ingestion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemoryIngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemorySyncStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.application.fakes.PageNumberCardSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.application.fakes.Records;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RunSyncSourceTest {

    private static final UUID CUSTOMER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final Instant START = Instant.parse("2026-11-20T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration SOURCE_WAIT = Duration.ofSeconds(30);
    private static final Duration RETRY = Duration.ofSeconds(1);

    private final InMemoryIngestionStore ingestion = new InMemoryIngestionStore();
    private final InMemorySyncStore syncs = new InMemorySyncStore();
    private final MutableClock clock = new MutableClock(START);
    private final PageNumberCardSource card = new PageNumberCardSource(2);
    private final List<Duration> pauses = new ArrayList<>();
    private final List<Throwable> classified = new ArrayList<>();
    private final FetchSourceForCustomer unit =
            new FetchSourceForCustomer(ingestion, List.of(card), clock, LEASE, new RecordingIngestionMetrics());
    private Sync sync;
    /** Runs on each pause, after the clock moved by it. */
    private Runnable onPause = () -> {};

    @BeforeEach
    void aSyncOfTheCustomer() {
        sync = Sync.requested(UUID.randomUUID(), CUSTOMER, START, List.of(Source.CARD));
        syncs.create(sync);
    }

    @AfterEach
    void clearTheInterruptFlag() {
        // A test that interrupts must not leave the flag to the next one.
        Thread.interrupted();
    }

    private RunSyncSource runner(FailureReasons reasons) {
        RunSyncSource.Pause pause = duration -> {
            pauses.add(duration);
            clock.advance(duration);
            onPause.run();
        };
        return new RunSyncSource(unit, syncs, reasons, clock, pause, SOURCE_WAIT, RETRY);
    }

    private RunSyncSource runner() {
        return runner(failure -> {
            classified.add(failure);
            return SyncFailureReason.REJECTED;
        });
    }

    private SyncSource card() {
        return syncs.get(sync.id()).sources().getFirst();
    }

    private void appendRecords(int count) {
        IntStream.range(0, count).forEach(i ->
                card.append(CUSTOMER, Records.candidate(Source.CARD, "C-" + i, START.minusSeconds(i))));
    }

    @Test
    void aUnitThatReadsToTheEndIsDoneWithItsHighestOutboxId() {
        appendRecords(3);

        runner().run(sync.id(), CUSTOMER, Source.CARD);

        assertThat(card()).isEqualTo(new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, 3));
        assertThat(ingestion.transactions()).hasSize(3);
        assertThat(pauses).isEmpty();
    }

    @Test
    void aFailedUnitIsFailedWithTheReasonTheAdaptersGiveItsCause() {
        appendRecords(3);
        card.failFromFetch(2);

        runner().run(sync.id(), CUSTOMER, Source.CARD);

        assertThat(card()).isEqualTo(new SyncSource(Source.CARD, SourceSyncStatus.FAILED, SyncFailureReason.REJECTED, 2));
        assertThat(classified).singleElement().isInstanceOf(RuntimeException.class);
    }

    @Test
    void aUnitThatThrowsIsFailedWithTheReasonOfWhatItThrew() {
        // POS has no adapter: the unit refuses it by throwing.
        Sync posSync = Sync.requested(UUID.randomUUID(), CUSTOMER, START, List.of(Source.POS));
        syncs.create(posSync);

        runner().run(posSync.id(), CUSTOMER, Source.POS);

        assertThat(syncs.get(posSync.id()).sources().getFirst())
                .isEqualTo(new SyncSource(Source.POS, SourceSyncStatus.FAILED, SyncFailureReason.REJECTED, 0));
        assertThat(classified).singleElement().isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aHeldCursorKeepsTheSourceInProgressUntilItIsReleasedThenRunsItsOwnUnit() {
        UUID scheduled = UUID.randomUUID();
        ingestion.claim(Source.CARD, CUSTOMER, scheduled, START, START.plus(LEASE));
        appendRecords(2);
        List<SourceSyncStatus> seenWhileHeld = new ArrayList<>();
        onPause = () -> {
            seenWhileHeld.add(card().status());
            if (pauses.size() == 3) {
                ingestion.release(Source.CARD, CUSTOMER, scheduled);
            }
        };

        runner().run(sync.id(), CUSTOMER, Source.CARD);

        assertThat(pauses).containsExactly(RETRY, RETRY, RETRY);
        assertThat(seenWhileHeld).containsOnly(SourceSyncStatus.IN_PROGRESS);
        assertThat(card()).isEqualTo(new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, 2));
        assertThat(ingestion.transactions()).as("records the held unit had not read").hasSize(2);
    }

    @Test
    void aCursorNotObtainedWithinTheSourceWaitIsATimeout() {
        ingestion.claim(Source.CARD, CUSTOMER, UUID.randomUUID(), START, START.plus(Duration.ofHours(1)));
        RunSyncSource runner = new RunSyncSource(unit, syncs, failure -> SyncFailureReason.REJECTED, clock,
                duration -> {
                    pauses.add(duration);
                    clock.advance(duration);
                },
                Duration.ofMillis(2500), RETRY);

        runner.run(sync.id(), CUSTOMER, Source.CARD);

        assertThat(pauses).as("the last wait ends at the deadline")
                .containsExactly(RETRY, RETRY, Duration.ofMillis(500));
        assertThat(card()).isEqualTo(new SyncSource(Source.CARD, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, 0));
    }

    @Test
    void anInterruptedWaitRecordsNothingAndKeepsTheInterrupt() {
        ingestion.claim(Source.CARD, CUSTOMER, UUID.randomUUID(), START, START.plus(LEASE));
        RunSyncSource runner = new RunSyncSource(unit, syncs, failure -> SyncFailureReason.REJECTED, clock,
                duration -> {
                    throw new InterruptedException();
                },
                SOURCE_WAIT, RETRY);

        runner.run(sync.id(), CUSTOMER, Source.CARD);

        assertThat(card().status()).isEqualTo(SourceSyncStatus.IN_PROGRESS);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }
}
