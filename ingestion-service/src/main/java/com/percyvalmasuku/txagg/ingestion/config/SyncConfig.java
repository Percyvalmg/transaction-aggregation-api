package com.percyvalmasuku.txagg.ingestion.config;

import com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler.SyncCompletionScheduler;
import com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler.SyncWorkers;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.SourceFailureReasons;
import com.percyvalmasuku.txagg.ingestion.application.CompleteSyncs;
import com.percyvalmasuku.txagg.ingestion.application.FailureReasons;
import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.FindSync;
import com.percyvalmasuku.txagg.ingestion.application.PollRegisteredCustomers;
import com.percyvalmasuku.txagg.ingestion.application.RequestSync;
import com.percyvalmasuku.txagg.ingestion.application.RunSyncSource;
import com.percyvalmasuku.txagg.ingestion.application.SyncStore;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires on-demand sync (AD-11): the request and read use cases, one source run per source on
 * threads of its own calling the same unit of work as polling, the periodic completion check on
 * Spring Boot's scheduler, and the start-up step that fails syncs a previous run left in progress.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({SyncProperties.class, BusinessZoneProperties.class})
public class SyncConfig {

    /** {@code txagg.business-zone}, for the API: a sync's times are shown at its offset. */
    @Bean
    ZoneId businessZone(BusinessZoneProperties properties) {
        return properties.businessZone();
    }

    @Bean
    SourceFailureReasons failureReasons() {
        return new SourceFailureReasons();
    }

    @Bean
    RunSyncSource runSyncSource(
            FetchSourceForCustomer unit,
            SyncStore store,
            FailureReasons reasons,
            Clock clock,
            SyncProperties properties) {
        return new RunSyncSource(
                unit, store, reasons, clock, Thread::sleep, properties.sourceWait(), properties.claimRetryInterval());
    }

    /** Closed with the context, which interrupts the sources still running. */
    @Bean
    SyncWorkers syncWorkers(RunSyncSource runSyncSource, ObjectProvider<ObservationRegistry> observations) {
        return new SyncWorkers(runSyncSource, observations.getIfAvailable(() -> ObservationRegistry.NOOP));
    }

    /** A sync covers the sources polling covers: every source with an adapter. */
    @Bean
    RequestSync requestSync(
            SyncStore store, SyncWorkers workers, Clock clock, PollRegisteredCustomers poll,
            SyncProperties properties) {
        return new RequestSync(store, workers, clock, poll.sources(), properties.cooldown());
    }

    @Bean
    FindSync findSync(SyncStore store) {
        return new FindSync(store);
    }

    @Bean
    CompleteSyncs completeSyncs(SyncStore store, Clock clock) {
        return new CompleteSyncs(store, clock);
    }

    @Bean
    SyncCompletionScheduler syncCompletionScheduler(CompleteSyncs completeSyncs) {
        return new SyncCompletionScheduler(completeSyncs);
    }

    /**
     * The start-up step; absent when {@code txagg.sync.recovery.enabled=false}, which only a test
     * that migrates to a version before the sync tables sets.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBooleanProperty(name = "txagg.sync.recovery.enabled", matchIfMissing = true)
    static class RecoveryConfig {

        /**
         * Once every bean exists, and before the web server takes a request, fails the syncs a
         * previous run of the service left in progress: nothing runs them any more.
         */
        @Bean
        SmartInitializingSingleton failInterruptedSyncs(CompleteSyncs completeSyncs) {
            return completeSyncs::failInterrupted;
        }
    }
}
