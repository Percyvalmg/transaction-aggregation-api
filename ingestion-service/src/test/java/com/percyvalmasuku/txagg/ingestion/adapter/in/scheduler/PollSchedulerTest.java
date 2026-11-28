package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.PollRegisteredCustomers;
import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.FakeSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.InMemoryIngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import com.percyvalmasuku.txagg.ingestion.application.fakes.OpaqueTokenEftSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.PageNumberCardSource;
import com.percyvalmasuku.txagg.ingestion.application.fakes.RecordingIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.application.fakes.Records;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Each source is polled on its own execution: a hung source holds back only its own rounds. */
class PollSchedulerTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final Instant START = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration INTERVAL = Duration.ofMillis(50);
    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private final InMemoryIngestionStore store = new InMemoryIngestionStore().register(ALICE);
    private final MutableClock clock = new MutableClock(START);
    private final FakeSource card = new PageNumberCardSource(2);
    private final HungSource hungPos = new HungSource();
    private PollScheduler scheduler;

    @AfterEach
    void stop() {
        hungPos.release.countDown();
        if (scheduler != null) {
            scheduler.stop();
        }
    }

    private PollScheduler scheduler(ObservationRegistry observations, TransactionSource... sources) {
        List<TransactionSource> wired = List.of(sources);
        PollRegisteredCustomers poll = new PollRegisteredCustomers(
                store,
                new FetchSourceForCustomer(
                        store, wired, clock, Duration.ofMinutes(2), new RecordingIngestionMetrics()),
                wired.stream().map(TransactionSource::source).toList(),
                new PollUnitObservation(observations));
        scheduler = new PollScheduler(poll, INTERVAL);
        return scheduler;
    }

    @Test
    void aHungSourceNeitherDelaysNorSkipsAnotherSourcesRounds() {
        PollScheduler polls = scheduler(ObservationRegistry.NOOP, hungPos, card);
        polls.start();
        await().atMost(PATIENCE).until(() -> hungPos.entered.get() == 1);

        int before = card.fetches();
        await().atMost(PATIENCE).until(() -> card.fetches() >= before + 5);
        card.append(ALICE, Records.candidate(Source.CARD, "CARD-late", START));
        await().atMost(PATIENCE).until(() -> store.transactions().size() == 1);

        assertThat(hungPos.entered).as("the hung round is not run again over itself").hasValue(1);
        assertThat(polls.isRunning()).isTrue();
    }

    @Test
    void stopInterruptsTheRoundsInProgressAndWaitsForThemToEnd() {
        PollScheduler polls = scheduler(ObservationRegistry.NOOP, hungPos, card);
        polls.start();
        await().atMost(PATIENCE).until(() -> hungPos.entered.get() == 1);

        polls.stop();

        assertThat(hungPos.ended).as("the interrupted round ended before stop returned").isTrue();
        assertThat(polls.isRunning()).isFalse();
        int fetches = card.fetches();
        await().during(INTERVAL.multipliedBy(4)).atMost(PATIENCE)
                .until(() -> card.fetches() == fetches);
    }

    @Test
    void eachUnitIsARootObservationTaggedWithItsSourceAndCustomer() {
        Set<String> observed = ConcurrentHashMap.newKeySet();
        ObservationRegistry observations = ObservationRegistry.create();
        observations.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                if (context.getName().equals(PollUnitObservation.OBSERVATION)) {
                    observed.add(context.getName()
                            + " source=" + context.getLowCardinalityKeyValue("source").getValue()
                            + " customerId=" + context.getHighCardinalityKeyValue("customerId").getValue()
                            + " root=" + (context.getParentObservation() == null));
                }
            }
        });
        FakeSource eft = new OpaqueTokenEftSource(2);

        scheduler(observations, card, eft).start();

        await().atMost(PATIENCE).until(() -> observed.size() == 2);
        assertThat(observed).containsExactlyInAnyOrder(
                PollUnitObservation.OBSERVATION + " source=CARD customerId=" + ALICE + " root=true",
                PollUnitObservation.OBSERVATION + " source=EFT customerId=" + ALICE + " root=true");
    }

    /** A POS source whose fetch blocks until released or interrupted. */
    private static final class HungSource implements TransactionSource {

        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger entered = new AtomicInteger();
        final AtomicBoolean ended = new AtomicBoolean();

        @Override
        public Source source() {
            return Source.POS;
        }

        @Override
        public SourcePage fetchPage(UUID customerId, Optional<String> cursor) {
            entered.incrementAndGet();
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
