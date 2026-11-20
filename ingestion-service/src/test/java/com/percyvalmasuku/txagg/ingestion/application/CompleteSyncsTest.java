package com.percyvalmasuku.txagg.ingestion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemorySyncStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CompleteSyncsTest {

    private static final Instant REQUESTED = Instant.parse("2026-11-20T10:00:00Z");

    private final InMemorySyncStore store = new InMemorySyncStore();
    private final MutableClock clock = new MutableClock(REQUESTED.plusSeconds(5));
    private final CompleteSyncs completeSyncs = new CompleteSyncs(store, clock);

    private Sync stored(SyncSource... sources) {
        Sync sync = new Sync(UUID.randomUUID(), UUID.randomUUID(), SyncStatus.IN_PROGRESS, REQUESTED, null,
                List.of(sources));
        store.put(sync);
        return sync;
    }

    private static SyncSource done(Source source, long lastOutboxId) {
        return new SyncSource(source, SourceSyncStatus.DONE, null, lastOutboxId);
    }

    private static SyncSource failed(Source source) {
        return new SyncSource(source, SourceSyncStatus.FAILED, SyncFailureReason.SOURCE_UNAVAILABLE, 4);
    }

    @Test
    void everySourceDoneStaysInProgressUntilTheRelayHasPublishedPastTheirRowsThenIsComplete() {
        Sync sync = stored(done(Source.CARD, 7), done(Source.EFT, 9));
        store.publishThrough(8);

        assertThat(completeSyncs.completeEnded()).isZero();
        assertThat(store.get(sync.id()).status()).isEqualTo(SyncStatus.IN_PROGRESS);

        store.publishThrough(9);
        clock.advance(Duration.ofSeconds(1));
        assertThat(completeSyncs.completeEnded()).isOne();

        Sync ended = store.get(sync.id());
        assertThat(ended.status()).isEqualTo(SyncStatus.COMPLETE);
        assertThat(ended.completedAt()).isEqualTo(clock.instant());
    }

    @Test
    void someSourcesFailedIsPartialOnceTheDoneSourcesRowsArePublished() {
        Sync sync = stored(done(Source.CARD, 3), failed(Source.POS));
        store.publishThrough(3);

        completeSyncs.completeEnded();

        assertThat(store.get(sync.id()).status()).isEqualTo(SyncStatus.PARTIAL);
    }

    @Test
    void everySourceFailedIsFailedWithoutWaitingForTheRelay() {
        Sync sync = stored(failed(Source.CARD), failed(Source.POS));

        completeSyncs.completeEnded();

        assertThat(store.get(sync.id()).status()).isEqualTo(SyncStatus.FAILED);
    }

    @Test
    void aSyncWithASourceStillRunningIsLeftInProgress() {
        Sync sync = stored(done(Source.CARD, 0), SyncSource.inProgress(Source.POS));

        assertThat(completeSyncs.completeEnded()).isZero();

        assertThat(store.get(sync.id()).status()).isEqualTo(SyncStatus.IN_PROGRESS);
    }

    @Test
    void aRestartFailsSyncsLeftInProgressAndTheirUnfinishedSourcesWithoutAReason() {
        Sync running = stored(done(Source.CARD, 2), SyncSource.inProgress(Source.POS));

        assertThat(completeSyncs.failInterrupted()).isOne();

        Sync failed = store.get(running.id());
        assertThat(failed.status()).isEqualTo(SyncStatus.FAILED);
        assertThat(failed.completedAt()).isEqualTo(clock.instant());
        assertThat(failed.sources()).containsExactly(
                done(Source.CARD, 2), new SyncSource(Source.POS, SourceSyncStatus.FAILED, null, 0));
        assertThat(completeSyncs.failInterrupted()).isZero();
    }
}
