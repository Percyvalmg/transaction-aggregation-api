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
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RequestSyncTest {

    private static final UUID CUSTOMER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");
    private static final Duration COOLDOWN = Duration.ofSeconds(60);
    private static final List<Source> SOURCES = List.of(Source.CARD, Source.EFT, Source.CASH_VOUCHER, Source.POS);

    private final InMemorySyncStore store = new InMemorySyncStore();
    private final MutableClock clock = new MutableClock(NOW);
    private final List<String> dispatched = new ArrayList<>();

    private RequestSync requestSync(SyncDispatcher dispatcher) {
        return new RequestSync(store, dispatcher, clock, SOURCES, COOLDOWN);
    }

    private final SyncDispatcher recording = (syncId, customerId, source) -> {
        // Nothing has run when the sync is stored: every source is still in progress.
        assertThat(store.get(syncId).sources()).allMatch(s -> s.status() == SourceSyncStatus.IN_PROGRESS);
        dispatched.add(syncId + "/" + customerId + "/" + source);
    };

    /** A sync of {@code customer} that ended with {@code status} at {@code completedAt}. */
    private static Sync ended(UUID customer, SyncStatus status, Instant completedAt) {
        return new Sync(UUID.randomUUID(), customer, status, completedAt.minusSeconds(5), completedAt, List.of());
    }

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
    void aSyncCoversAtLeastOneSourceAndTheCooldownIsNotNegative() {
        List<Source> none = List.of();
        Duration negative = Duration.ofSeconds(-1);
        assertThatThrownBy(() -> new RequestSync(store, recording, clock, none, COOLDOWN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RequestSync(store, recording, clock, SOURCES, negative))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- One sync in flight (FR11) ---------------------------------------------------------------

    @Test
    void aRequestWhileASyncIsInFlightGetsThatSyncAndStartsNothing() {
        store.register(CUSTOMER);
        Sync inFlight = requestSync(recording).request(CUSTOMER);
        dispatched.clear();
        clock.advance(Duration.ofSeconds(3));

        Sync again = requestSync(recording).request(CUSTOMER);

        assertThat(again).isEqualTo(inFlight);
        assertThat(store.all()).containsExactly(inFlight);
        assertThat(dispatched).isEmpty();
    }

    @Test
    void anotherCustomersSyncInFlightDoesNotStopMine() {
        store.register(CUSTOMER);
        store.register(OTHER);
        Sync theirs = requestSync(recording).request(OTHER);

        Sync mine = requestSync(recording).request(CUSTOMER);

        assertThat(mine.id()).isNotEqualTo(theirs.id());
        assertThat(mine.customerId()).isEqualTo(CUSTOMER);
        assertThat(store.all()).containsExactly(theirs, mine);
    }

    // --- The cooldown (FR12) ---------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = SyncStatus.class, names = {"COMPLETE", "PARTIAL"})
    void insideTheCooldownTheRequestIsRefusedWithTheWaitRoundedUpToWholeSeconds(SyncStatus status) {
        store.register(CUSTOMER);
        Sync last = ended(CUSTOMER, status, NOW.minusMillis(10_200));
        store.put(last);
        RequestSync requestSync = requestSync(recording);

        assertThatThrownBy(() -> requestSync.request(CUSTOMER))
                .isInstanceOfSatisfying(SyncCoolingDownException.class, refused -> {
                    assertThat(refused.remaining()).isEqualTo(Duration.ofMillis(49_800));
                    assertThat(refused.retryAfterSeconds()).isEqualTo(50);
                });
        assertThat(store.all()).containsExactly(last);
        assertThat(dispatched).isEmpty();
    }

    @Test
    void onceTheCooldownHasPassedOnTheClockASyncIsCreated() {
        store.register(CUSTOMER);
        store.put(ended(CUSTOMER, SyncStatus.COMPLETE, NOW));
        RequestSync requestSync = requestSync(recording);
        clock.advance(COOLDOWN.minusNanos(1_000));
        assertThatThrownBy(() -> requestSync.request(CUSTOMER))
                .isInstanceOfSatisfying(SyncCoolingDownException.class,
                        refused -> assertThat(refused.retryAfterSeconds()).isEqualTo(1));

        clock.advance(Duration.ofNanos(1_000));
        Sync sync = requestSync.request(CUSTOMER);

        assertThat(sync.requestedAt()).isEqualTo(NOW.plus(COOLDOWN));
        assertThat(store.all()).hasSize(2).contains(sync);
    }

    @Test
    void aFailedSyncStartsNoCooldown() {
        store.register(CUSTOMER);
        store.put(ended(CUSTOMER, SyncStatus.FAILED, NOW));

        Sync sync = requestSync(recording).request(CUSTOMER);

        assertThat(store.all()).hasSize(2).contains(sync);
        assertThat(dispatched).hasSize(SOURCES.size());
    }

    @Test
    void theLastSyncToEndDecidesNotAnEarlierOne() {
        store.register(CUSTOMER);
        // Inside the cooldown, but not the last sync to end.
        store.put(ended(CUSTOMER, SyncStatus.COMPLETE, NOW.minusSeconds(10)));
        store.put(ended(CUSTOMER, SyncStatus.FAILED, NOW.minusSeconds(1)));

        assertThat(requestSync(recording).request(CUSTOMER).status()).isEqualTo(SyncStatus.IN_PROGRESS);
    }

    @Test
    void aZeroCooldownRefusesNothing() {
        store.register(CUSTOMER);
        store.put(ended(CUSTOMER, SyncStatus.COMPLETE, NOW));

        Sync sync = new RequestSync(store, recording, clock, SOURCES, Duration.ZERO).request(CUSTOMER);

        assertThat(store.all()).hasSize(2).contains(sync);
    }

    // --- A sync that ends between the two steps --------------------------------------------------

    @Test
    void aSyncThatEndedFailedBetweenTheStepsIsFollowedByANewOne() {
        Sync failed = ended(CUSTOMER, SyncStatus.FAILED, NOW);
        AtomicInteger creates = new AtomicInteger();
        // The first insert sees the sync in flight; by the time it is read again it has failed.
        SyncStore racing = store(creates, attempt -> attempt > 1, Optional.of(failed));

        Sync sync = new RequestSync(racing, (syncId, customerId, source) -> { }, clock, SOURCES, COOLDOWN)
                .request(CUSTOMER);

        assertThat(sync.id()).isNotEqualTo(failed.id());
        assertThat(creates).hasValue(2);
    }

    @Test
    void aRequestThatNeverSettlesFailsAfterTheLastAttempt() {
        AtomicInteger creates = new AtomicInteger();
        SyncStore neverSettles = store(creates, attempt -> false, Optional.empty());
        RequestSync requestSync = new RequestSync(neverSettles, recording, clock, SOURCES, COOLDOWN);

        assertThatThrownBy(() -> requestSync.request(CUSTOMER)).isInstanceOf(IllegalStateException.class);
        assertThat(creates).hasValue(RequestSync.MAX_ATTEMPTS);
    }

    /** A store whose customer is registered, whose n-th insert succeeds as {@code stores} says, and whose last sync is {@code last}. */
    private static SyncStore store(
            AtomicInteger creates, IntPredicate stores, Optional<Sync> last) {
        return (SyncStore) Proxy.newProxyInstance(
                SyncStore.class.getClassLoader(), new Class<?>[] {SyncStore.class}, (proxy, method, args) ->
                        switch (method.getName()) {
                            case "isRegistered" -> true;
                            case "create" -> stores.test(creates.incrementAndGet());
                            case "last" -> last;
                            default -> throw new UnsupportedOperationException(method.getName());
                        });
    }
}
