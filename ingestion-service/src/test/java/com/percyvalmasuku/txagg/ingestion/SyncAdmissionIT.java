package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.ingestion.application.RequestSync;
import com.percyvalmasuku.txagg.ingestion.application.SyncCoolingDownException;
import com.percyvalmasuku.txagg.ingestion.application.SyncDispatcher;
import com.percyvalmasuku.txagg.ingestion.application.SyncStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * One sync in flight per customer and the cooldown (Story 6.2, AD-11), decided by PostgreSQL: the
 * request use case on the real store, with a clock the test moves and sources that never run.
 */
class SyncAdmissionIT extends SharedDatabaseContext {

    private static final Instant START = Instant.parse("2026-11-20T10:00:00Z");
    private static final Duration COOLDOWN = Duration.ofSeconds(60);
    private static final List<Source> ALL = List.of(Source.CARD, Source.EFT, Source.CASH_VOUCHER, Source.POS);
    private static final SyncDispatcher NOTHING_RUNS = (syncId, customerId, source) -> { };

    @Autowired
    private SyncStore store;

    @Autowired
    private DataSource dataSource;

    private final MutableClock clock = new MutableClock(START);
    private final UUID customer = UUID.randomUUID();
    private final List<UUID> registered = new ArrayList<>();
    private RequestSync requestSync;

    @BeforeEach
    void noSyncAndARegisteredCustomer() {
        jdbc.sql("truncate sync_source_status, sync_job").update();
        register(customer);
        requestSync = new RequestSync(store, NOTHING_RUNS, clock, ALL, COOLDOWN);
    }

    @AfterEach
    void unregister() {
        jdbc.sql("delete from customer_registry where customer_id in (:ids)").param("ids", registered).update();
    }

    private void register(UUID customerId) {
        jdbc.sql("insert into customer_registry (customer_id) values (:id)").param("id", customerId).update();
        registered.add(customerId);
    }

    private long syncs(UUID customerId) {
        return jdbc.sql("select count(*) from sync_job where customer_id = :id")
                .param("id", customerId)
                .query(Long.class)
                .single();
    }

    // --- One sync in flight ----------------------------------------------------------------------

    @Test
    void aRequestWhileASyncIsInFlightGetsThatSyncAndCreatesNoOther() {
        Sync inFlight = requestSync.request(customer);
        clock.advance(Duration.ofSeconds(2));

        assertThat(requestSync.request(customer)).isEqualTo(inFlight);
        assertThat(syncs(customer)).isOne();
        assertThat(count("select count(*) from sync_source_status")).isEqualTo(ALL.size());
    }

    @Test
    void manyConcurrentRequestsCreateExactlyOneSyncAndEveryOneGetsIt() throws Exception {
        List<Sync> answers = concurrently(16, () -> requestSync.request(customer));

        assertThat(answers).extracting(Sync::id).containsOnly(answers.getFirst().id());
        assertThat(syncs(customer)).isOne();
        assertThat(count("select count(*) from sync_source_status")).isEqualTo(ALL.size());
    }

    @Test
    void anotherCustomersSyncInFlightDoesNotStopMine() {
        UUID other = UUID.randomUUID();
        register(other);
        Sync theirs = requestSync.request(other);

        Sync mine = requestSync.request(customer);

        assertThat(mine.id()).isNotEqualTo(theirs.id());
        assertThat(store.last(customer)).contains(mine);
        assertThat(store.last(other)).contains(theirs);
    }

    @Test
    void theIndexRefusesASecondSyncInFlightWhateverWritesIt() {
        requestSync.request(customer);

        JdbcClient.StatementSpec secondInFlight = jdbc.sql("""
                        insert into sync_job (id, customer_id, status, requested_at)
                        values (gen_random_uuid(), :customer, 'IN_PROGRESS', now())""")
                .param("customer", customer);

        assertThatThrownBy(secondInFlight::update).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void aRequestThatMeetsAnotherOnesUncommittedSyncAtTheIndexWaitsThenStoresNothing() throws Exception {
        Sync candidate = Sync.requested(UUID.randomUUID(), customer, START, ALL);
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement insert = other.prepareStatement("""
                    insert into sync_job (id, customer_id, status, requested_at)
                    values (gen_random_uuid(), ?, 'IN_PROGRESS', now())""")) {
                insert.setObject(1, customer);
                insert.executeUpdate();
            }
            try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
                // Invisible to the statement's check, so it reaches the index and waits there.
                Future<Boolean> created = executor.submit(() -> store.create(candidate, START));
                await().atMost(Duration.ofSeconds(10)).until(() -> count(
                        "select count(*) from pg_stat_activity where wait_event_type = 'Lock'") > 0);
                assertThat(created).isNotDone();

                other.commit();

                assertThat(created.get(10, TimeUnit.SECONDS)).isFalse();
            }
        }
        assertThat(syncs(customer)).isOne();
        assertThat(count("select count(*) from sync_source_status")).isZero();
    }

    @Test
    void aLastSyncWithoutSourceRowsIsStillReadAndStillDecides() {
        jdbc.sql("""
                        insert into sync_job (id, customer_id, status, requested_at, completed_at)
                        values (gen_random_uuid(), :customer, 'COMPLETE', :at, :at)""")
                .param("customer", customer)
                .param("at", OffsetDateTime.ofInstant(START, ZoneOffset.UTC))
                .update();

        assertThat(store.last(customer)).hasValueSatisfying(last -> assertThat(last.sources()).isEmpty());
        assertThatThrownBy(() -> requestSync.request(customer)).isInstanceOf(SyncCoolingDownException.class);
    }

    // --- The cooldown ----------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = SyncStatus.class, names = {"COMPLETE", "PARTIAL"})
    void insideTheCooldownARequestIsRefusedUntilTheClockPassesIt(SyncStatus status) {
        Sync first = requestSync.request(customer);
        store.end(first.id(), status, clock.instant());
        clock.advance(Duration.ofMillis(10_200));

        assertThatThrownBy(() -> requestSync.request(customer))
                .isInstanceOfSatisfying(SyncCoolingDownException.class,
                        refused -> assertThat(refused.retryAfterSeconds()).isEqualTo(50));
        assertThat(syncs(customer)).isOne();

        clock.advance(Duration.ofMillis(49_800));
        Sync next = requestSync.request(customer);
        assertThat(next.id()).isNotEqualTo(first.id());
        assertThat(store.last(customer)).contains(next);
    }

    @Test
    void aFailedSyncStartsNoCooldown() {
        Sync failed = requestSync.request(customer);
        store.end(failed.id(), SyncStatus.FAILED, clock.instant());

        Sync next = requestSync.request(customer);

        assertThat(next.id()).isNotEqualTo(failed.id());
        assertThat(syncs(customer)).isEqualTo(2);
    }

    @Test
    void theLastSyncIsTheOneInFlightElseTheOneThatEndedLast() {
        assertThat(store.last(customer)).isEmpty();
        Sync first = requestSync.request(customer);
        assertThat(store.last(customer)).contains(first);

        store.end(first.id(), SyncStatus.FAILED, clock.instant());
        clock.advance(Duration.ofSeconds(1));
        Sync second = requestSync.request(customer);
        assertThat(store.last(customer)).contains(second);

        clock.advance(Duration.ofSeconds(1));
        store.end(second.id(), SyncStatus.COMPLETE, clock.instant());
        assertThat(store.last(customer)).hasValueSatisfying(last -> {
            assertThat(last.id()).isEqualTo(second.id());
            assertThat(last.status()).isEqualTo(SyncStatus.COMPLETE);
        });
    }

    @Test
    void requestsArrivingAsASyncCompletesGetItOrTheCooldownAndNeverASecondSync() throws Exception {
        int rounds = 20;
        for (int round = 0; round < rounds; round++) {
            clock.advance(COOLDOWN.plusSeconds(1));
            Sync inFlight = requestSync.request(customer);
            Instant completedAt = clock.instant();

            List<Object> answers = concurrently(9, index -> {
                if (index == 0) {
                    return store.end(inFlight.id(), SyncStatus.COMPLETE, completedAt);
                }
                try {
                    return requestSync.request(customer).id();
                } catch (SyncCoolingDownException refused) {
                    return refused;
                }
            });

            assertThat(answers.getFirst()).isEqualTo(true);
            assertThat(answers.subList(1, answers.size())).allSatisfy(answer -> assertThat(answer)
                    .satisfiesAnyOf(
                            id -> assertThat(id).isEqualTo(inFlight.id()),
                            refused -> assertThat(refused).isInstanceOf(SyncCoolingDownException.class)));
        }
        assertThat(syncs(customer)).isEqualTo(rounds);
    }

    /** Runs {@code tasks} copies of {@code task} released together; their answers in order. */
    private static <T> List<T> concurrently(int tasks, Callable<T> task) throws Exception {
        return concurrently(tasks, index -> task.call());
    }

    private interface IndexedTask<T> {
        T call(int index) throws Exception;
    }

    private static <T> List<T> concurrently(int tasks, IndexedTask<T> task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(tasks)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    start.await();
                    return task.call(index);
                }));
            }
            start.countDown();
            List<T> answers = new ArrayList<>();
            for (Future<T> future : futures) {
                try {
                    answers.add(future.get());
                } catch (ExecutionException e) {
                    throw new AssertionError("a concurrent request failed", e.getCause());
                }
            }
            return answers;
        }
    }
}
