package com.percyvalmasuku.txagg.ingestion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemorySyncStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

class RequestSyncTest {

    private static final UUID CUSTOMER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");
    private static final List<Source> SOURCES = List.of(Source.CARD, Source.EFT, Source.CASH_VOUCHER, Source.POS);

    private final InMemorySyncStore store = new InMemorySyncStore();
    private final MutableClock clock = new MutableClock(NOW);
    private final List<String> dispatched = new ArrayList<>();

    private RequestSync requestSync(SyncDispatcher dispatcher) {
        return new RequestSync(store, dispatcher, clock, SOURCES);
    }

    private final SyncDispatcher recording = (syncId, customerId, source) -> {
        // Nothing has run when the sync is stored: every source is still in progress.
        assertThat(store.get(syncId).sources()).allMatch(s -> s.status() == SourceSyncStatus.IN_PROGRESS);
        dispatched.add(syncId + "/" + customerId + "/" + source);
    };

    @Test
    void aRegisteredCustomersSyncIsStoredInProgressThenEverySourceIsStarted() {
        store.register(CUSTOMER);

        Sync sync = requestSync(recording).request(CUSTOMER);

        assertThat(sync.customerId()).isEqualTo(CUSTOMER);
        assertThat(sync.status()).isEqualTo(SyncStatus.IN_PROGRESS);
        assertThat(sync.requestedAt()).isEqualTo(NOW);
        assertThat(sync.sources()).extracting(SyncSource::source).containsExactlyElementsOf(SOURCES);
        assertThat(store.all()).containsExactly(sync);
        assertThat(dispatched).containsExactlyElementsOf(
                SOURCES.stream().map(source -> sync.id() + "/" + CUSTOMER + "/" + source).toList());
    }

    @Test
    void anUnregisteredCustomerIsRefusedAndNothingIsCreatedOrStarted() {
        RequestSync requestSync = requestSync(recording);

        assertThatThrownBy(() -> requestSync.request(CUSTOMER)).isInstanceOf(CustomerNotRegisteredException.class);

        assertThat(store.all()).isEmpty();
        assertThat(dispatched).isEmpty();
    }

    @Test
    void aSourceThatCannotBeStartedFailsAndTheOthersStillStart() {
        store.register(CUSTOMER);
        SyncDispatcher refusesPos = (syncId, customerId, source) -> {
            if (source == Source.POS) {
                throw new RejectedExecutionException("stopping");
            }
            dispatched.add(source.name());
        };

        Sync sync = requestSync(refusesPos).request(CUSTOMER);

        assertThat(dispatched).containsExactly("CARD", "EFT", "CASH_VOUCHER");
        assertThat(store.get(sync.id()).sources()).last()
                .isEqualTo(new SyncSource(Source.POS, SourceSyncStatus.FAILED, SyncFailureReason.SOURCE_UNAVAILABLE, 0));
    }

    @Test
    void aSyncCoversAtLeastOneSource() {
        List<Source> none = List.of();
        assertThatThrownBy(() -> new RequestSync(store, recording, clock, none))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
