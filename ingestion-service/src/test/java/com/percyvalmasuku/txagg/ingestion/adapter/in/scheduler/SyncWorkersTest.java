package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.RunSyncSource;
import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemoryIngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemorySyncStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Each sync source on a thread of its own, observed and correlated; closing interrupts the rest. */
class SyncWorkersTest {

    private static final UUID CUSTOMER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final Instant START = Instant.parse("2026-11-20T10:00:00Z");
    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private final InMemoryIngestionStore ingestion = new InMemoryIngestionStore().register(CUSTOMER);
    private final InMemorySyncStore syncs = new InMemorySyncStore();
    private final MutableClock clock = new MutableClock(START);
    private final Map<Source, String> mdcSyncIds = new ConcurrentHashMap<>();
    private final HungSource hungPos = new HungSource();
    private SyncWorkers workers;

    @AfterEach
    void stop() {
        hungPos.release.countDown();
        if (workers != null) {
            workers.close();
        }
    }

    private SyncWorkers workers(ObservationRegistry observations) {
        List<TransactionSource> wired = List.of(new EmptySource(Source.CARD), hungPos);
        FetchSourceForCustomer unit = new FetchSourceForCustomer(
                ingestion, wired, clock, Duration.ofMinutes(2), new RecordingIngestionMetrics());
        RunSyncSource run = new RunSyncSource(unit, syncs, failure -> null, clock, Thread::sleep,
                Duration.ofSeconds(30), Duration.ofSeconds(1));
        workers = new SyncWorkers(run, observations);
        return workers;
    }

    private Sync requested() {
        Sync sync = Sync.requested(UUID.randomUUID(), CUSTOMER, START, List.of(Source.CARD, Source.POS));
        syncs.create(sync);
        return sync;
    }

    @Test
    void eachSourceRunIsAnObservationTaggedWithItsSourceSyncAndCustomerAndLogsItsSyncId() {
        Map<String, String> observed = new ConcurrentHashMap<>();
        ObservationRegistry observations = ObservationRegistry.create();
        observations.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                observed.put(context.getName(), context.getLowCardinalityKeyValue("source").getValue()
                        + " " + context.getHighCardinalityKeyValue("syncId").getValue()
                        + " " + context.getHighCardinalityKeyValue("customerId").getValue());
            }
        });
        Sync sync = requested();

        workers(observations).dispatch(sync.id(), CUSTOMER, Source.CARD);

        await().atMost(PATIENCE).until(() -> observed.containsKey(SyncWorkers.OBSERVATION));
        assertThat(observed).containsEntry(SyncWorkers.OBSERVATION, "CARD " + sync.id() + " " + CUSTOMER);
        assertThat(mdcSyncIds).containsEntry(Source.CARD, sync.id().toString());
        assertThat(syncs.get(sync.id()).sources().getFirst())
                .isEqualTo(new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, 0));
    }

    @Test
    void aHungSourceDelaysNoOtherAndClosingInterruptsItAndWaitsForItToEnd() {
        Sync sync = requested();
        SyncWorkers running = workers(ObservationRegistry.NOOP);

        running.dispatch(sync.id(), CUSTOMER, Source.POS);
        running.dispatch(sync.id(), CUSTOMER, Source.CARD);
        await().atMost(PATIENCE).until(() -> hungPos.entered.getCount() == 0);
        await().atMost(PATIENCE).until(() -> syncs.get(sync.id()).sources().getFirst().status()
                == SourceSyncStatus.DONE);

        running.close();

        assertThat(hungPos.ended).as("the interrupted run ended before close returned").isTrue();
        assertThat(syncs.get(sync.id()).sources().get(1))
                .as("an interrupted source records nothing: the next start fails it")
                .isEqualTo(SyncSource.inProgress(Source.POS));
    }

    /** A source with nothing to read, which notes the {@code syncId} its log lines carry. */
    private final class EmptySource implements TransactionSource {

        private final Source source;

        EmptySource(Source source) {
            this.source = source;
        }

        @Override
        public Source source() {
            return source;
        }

        @Override
        public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
            mdcSyncIds.put(source, String.valueOf(MDC.get("syncId")));
            return SourcePage.empty();
        }
    }

    /** A POS source whose fetch blocks until released or interrupted. */
    private static final class HungSource implements TransactionSource {

        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch entered = new CountDownLatch(1);
        final AtomicBoolean ended = new AtomicBoolean();

        @Override
        public Source source() {
            return Source.POS;
        }

        @Override
        public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
            entered.countDown();
            try {
                if (!release.await(1, TimeUnit.MINUTES)) {
                    throw new IllegalStateException("never released");
                }
                return SourcePage.empty();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            } finally {
                ended.set(true);
            }
        }
    }
}
