package com.percyvalmasuku.txagg.ingestion.config;

import com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler.PollScheduler;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardSourceSettings;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardTransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.PollRegisteredCustomers;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Wires the ingestion unit of work with every {@link TransactionSource} adapter in the context, the
 * poll round over registered customers and wired sources, and its scheduler.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IngestionProperties.class)
public class IngestionConfig {

    /** The card adapter, with its own HTTP client and timeouts; closed with the context. */
    @Bean
    CardTransactionSource cardTransactionSource(IngestionProperties properties) {
        IngestionProperties.Card card = properties.card();
        return new CardTransactionSource(
                new CardSourceSettings(card.baseUrl(), card.connectTimeout(), card.responseTimeout()));
    }

    @Bean
    FetchSourceForCustomer fetchSourceForCustomer(
            IngestionStore store,
            ObjectProvider<TransactionSource> sources,
            Clock clock,
            IngestionProperties properties) {
        return new FetchSourceForCustomer(
                store, sources.orderedStream().toList(), clock, properties.cursorLease());
    }

    /** Polls only the sources that have an adapter: the unit refuses any other. */
    @Bean
    PollRegisteredCustomers pollRegisteredCustomers(
            IngestionStore store, FetchSourceForCustomer unit, ObjectProvider<TransactionSource> sources) {
        List<Source> wired = sources.orderedStream().map(TransactionSource::source).toList();
        return new PollRegisteredCustomers(store, unit, wired);
    }

    /** The trigger; absent when {@code txagg.ingestion.scheduler.enabled=false}. */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnBooleanProperty(name = "txagg.ingestion.scheduler.enabled", matchIfMissing = true)
    static class SchedulerConfig {

        @Bean
        PollScheduler pollScheduler(PollRegisteredCustomers poll) {
            return new PollScheduler(poll);
        }
    }
}
