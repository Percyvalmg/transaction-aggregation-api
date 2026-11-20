package com.percyvalmasuku.txagg.ingestion.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SyncTest {

    private static final Instant AT = Instant.parse("2026-11-20T10:00:00Z");

    private static Sync with(SyncSource... sources) {
        return new Sync(UUID.randomUUID(), UUID.randomUUID(), SyncStatus.IN_PROGRESS, AT, null, List.of(sources));
    }

    private static SyncSource done(Source source, long lastOutboxId) {
        return new SyncSource(source, SourceSyncStatus.DONE, null, lastOutboxId);
    }

    private static SyncSource failed(Source source, long lastOutboxId) {
        return new SyncSource(source, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, lastOutboxId);
    }

    @Test
    void aRequestedSyncHasEverySourceInProgressAndNoEnd() {
        Sync sync = Sync.requested(UUID.randomUUID(), UUID.randomUUID(), AT, List.of(Source.CARD, Source.POS));

        assertThat(sync.status()).isEqualTo(SyncStatus.IN_PROGRESS);
        assertThat(sync.completedAt()).isNull();
        assertThat(sync.sources()).containsExactly(SyncSource.inProgress(Source.CARD), SyncSource.inProgress(Source.POS));
        assertThat(sync.everySourceEnded()).isFalse();
        assertThat(sync.endStatus()).isEmpty();
    }

    @Test
    void endsCompleteWhenEverySourceIsDone() {
        assertThat(with(done(Source.CARD, 3), done(Source.EFT, 0)).endStatus()).contains(SyncStatus.COMPLETE);
    }

    @Test
    void endsPartialWhenSomeSourcesFailed() {
        assertThat(with(done(Source.CARD, 3), failed(Source.EFT, 0)).endStatus()).contains(SyncStatus.PARTIAL);
    }

    @Test
    void endsFailedWhenEverySourceFailed() {
        assertThat(with(failed(Source.CARD, 0), failed(Source.EFT, 0)).endStatus()).contains(SyncStatus.FAILED);
    }

    @Test
    void hasNoEndWhileASourceRuns() {
        assertThat(with(done(Source.CARD, 3), SyncSource.inProgress(Source.EFT)).endStatus()).isEmpty();
    }

    @Test
    void waitsOnlyForTheRowsOfDoneSources() {
        assertThat(with(done(Source.CARD, 3), failed(Source.EFT, 9), done(Source.POS, 7)).outboxIdToPublish())
                .isEqualTo(7);
        assertThat(with(failed(Source.CARD, 9)).outboxIdToPublish()).isZero();
    }

    @Test
    void onlyACompleteOrPartialEndStartsACooldown() {
        Duration cooldown = Duration.ofSeconds(60);
        Instant ended = AT.plusSeconds(5);
        UUID id = UUID.randomUUID();

        assertThat(new Sync(id, id, SyncStatus.COMPLETE, AT, ended, List.of()).cooldownEndsAt(cooldown))
                .contains(ended.plus(cooldown));
        assertThat(new Sync(id, id, SyncStatus.PARTIAL, AT, ended, List.of()).cooldownEndsAt(cooldown))
                .contains(ended.plus(cooldown));
        assertThat(new Sync(id, id, SyncStatus.FAILED, AT, ended, List.of()).cooldownEndsAt(cooldown)).isEmpty();
        assertThat(with(SyncSource.inProgress(Source.CARD)).cooldownEndsAt(cooldown)).isEmpty();
    }

    @Test
    void refusesInconsistentStates() {
        UUID id = UUID.randomUUID();
        List<SyncSource> none = List.of();
        assertThatThrownBy(() -> new Sync(id, id, SyncStatus.COMPLETE, AT, null, none))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Sync(id, id, SyncStatus.IN_PROGRESS, AT, AT, none))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SyncSource(Source.CARD, SourceSyncStatus.DONE, SyncFailureReason.TIMEOUT, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, -1))
                .isInstanceOf(IllegalArgumentException.class);
        List<Source> noSource = List.of();
        assertThatThrownBy(() -> Sync.requested(id, id, AT, noSource)).isInstanceOf(IllegalArgumentException.class);
    }
}
