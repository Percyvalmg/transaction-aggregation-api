package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import com.percyvalmasuku.txagg.ingestion.application.RunSyncSource;
import com.percyvalmasuku.txagg.ingestion.application.SyncDispatcher;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Runs each source of a sync on a virtual thread of its own, so a hung or failing source delays
 * neither the request nor the sync's other sources (AD-11). Each run is a {@value #OBSERVATION}
 * observation whose span carries only {@code source}, {@code syncId} and {@code customerId}; its
 * log lines carry {@code syncId} in the MDC only, beside the {@code source} and {@code customerId}
 * the unit of work logs itself (NFR5). Nothing logged inside the run adds {@code syncId} as a
 * key-value pair: the ECS encoder drops a line whose key is also in the MDC.
 *
 * <p>Closed with the context: runs in progress are interrupted and waited for at most
 * {@link #STOP_TIMEOUT}; a source left unfinished is failed when the service starts again.
 */
public class SyncWorkers implements SyncDispatcher, AutoCloseable {

    static final String OBSERVATION = "txagg.sync.source";
    static final Duration STOP_TIMEOUT = Duration.ofSeconds(5);

    private static final String SYNC_ID = "syncId";
    private static final String CUSTOMER_ID = "customerId";
    private static final String SOURCE = "source";
    private static final Logger log = LoggerFactory.getLogger(SyncWorkers.class);

    private final RunSyncSource runSyncSource;
    private final ObservationRegistry observations;
    private final ExecutorService threads =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("sync-", 0).factory());

    public SyncWorkers(RunSyncSource runSyncSource, ObservationRegistry observations) {
        this.runSyncSource = Objects.requireNonNull(runSyncSource, "runSyncSource");
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    @Override
    public void dispatch(UUID syncId, UUID customerId, Source source) {
        threads.execute(() -> run(syncId, customerId, source));
    }

    private void run(UUID syncId, UUID customerId, Source source) {
        try (var _ = MDC.putCloseable(SYNC_ID, syncId.toString())) {
            Observation.createNotStarted(OBSERVATION, observations)
                    .lowCardinalityKeyValue(SOURCE, source.name())
                    .highCardinalityKeyValue(SYNC_ID, syncId.toString())
                    .highCardinalityKeyValue(CUSTOMER_ID, customerId.toString())
                    .observe(() -> runSyncSource.run(syncId, customerId, source));
        } catch (RuntimeException e) {
            // The MDC is closed by now, so syncId is a key-value pair here and nowhere else.
            // The source stays IN_PROGRESS until the service starts again; only the type is logged.
            log.atWarn()
                    .addKeyValue(SYNC_ID, syncId)
                    .addKeyValue(CUSTOMER_ID, customerId)
                    .addKeyValue(SOURCE, source)
                    .log("Sync source could not record how it ended ({})", e.getClass().getSimpleName());
        }
    }

    /** Interrupts the runs in progress and waits at most {@link #STOP_TIMEOUT} for them to end. */
    @Override
    public void close() {
        threads.shutdownNow();
        try {
            if (!threads.awaitTermination(STOP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                log.atWarn().log("Sync sources still running after {}; they are failed at the next start",
                        STOP_TIMEOUT);
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }
}
