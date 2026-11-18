package com.percyvalmasuku.txagg.ingestion.config;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler.PollScheduler;
import com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler.RelayScheduler;
import com.percyvalmasuku.txagg.ingestion.adapter.out.messaging.KafkaOutboxRelay;
import com.percyvalmasuku.txagg.ingestion.adapter.out.metrics.MicrometerIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardSourceSettings;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.cashvoucher.CashVoucherSourceSettings;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.cashvoucher.CashVoucherTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft.EftSourceSettings;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft.EftTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.pos.PosSourceSettings;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.pos.PosTransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.IngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.OutboxRelay;
import com.percyvalmasuku.txagg.ingestion.application.PollRegisteredCustomers;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Wires the ingestion unit of work with every {@link TransactionSource} adapter in the context, the
 * poll round over registered customers and wired sources, the outbox relay, the topic it publishes
 * to, and the two schedulers. Each scheduler can be switched off on its own.
 *
 * <p>The adapters are beans so that their {@code fetchPage} is called through the Resilience4j
 * proxy (each adapter's own retry, circuit breaker and bulkhead, configured under
 * {@code resilience4j.*}): the unit of work, another bean, makes the call.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties({IngestionProperties.class, OutboxProperties.class, TopicProperties.class})
public class IngestionConfig {

    /** The card adapter, with its own HTTP client and timeouts; closed with the context. */
    @Bean
    CardTransactionSource cardTransactionSource(IngestionProperties properties) {
        IngestionProperties.Card card = properties.card();
        return new CardTransactionSource(
                new CardSourceSettings(card.baseUrl(), card.connectTimeout(), card.responseTimeout()));
    }

    /** The EFT adapter, with its own HTTP client and timeouts; closed with the context. */
    @Bean
    EftTransactionSource eftTransactionSource(IngestionProperties properties) {
        IngestionProperties.Eft eft = properties.eft();
        return new EftTransactionSource(
                new EftSourceSettings(eft.baseUrl(), eft.connectTimeout(), eft.responseTimeout()));
    }

    /** The cash-voucher adapter, with its own HTTP client and timeouts; closed with the context. */
    @Bean
    CashVoucherTransactionSource cashVoucherTransactionSource(IngestionProperties properties) {
        IngestionProperties.CashVoucher cashVoucher = properties.cashVoucher();
        return new CashVoucherTransactionSource(new CashVoucherSourceSettings(
                cashVoucher.baseUrl(), cashVoucher.connectTimeout(), cashVoucher.responseTimeout()));
    }

    /** The POS adapter, with its own HTTP client and timeouts; closed with the context. */
    @Bean
    PosTransactionSource posTransactionSource(IngestionProperties properties) {
        IngestionProperties.Pos pos = properties.pos();
        return new PosTransactionSource(
                new PosSourceSettings(pos.baseUrl(), pos.connectTimeout(), pos.responseTimeout()));
    }

    /**
     * The per-source ingestion counters, on the service's meter registry (exported over OTLP with
     * the Resilience4j instance meters the starter binds there).
     */
    @Bean
    MicrometerIngestionMetrics ingestionMetrics(MeterRegistry registry) {
        return new MicrometerIngestionMetrics(registry);
    }

    @Bean
    FetchSourceForCustomer fetchSourceForCustomer(
            IngestionStore store,
            ObjectProvider<TransactionSource> sources,
            Clock clock,
            IngestionProperties properties,
            IngestionMetrics metrics) {
        return new FetchSourceForCustomer(
                store, sources.orderedStream().toList(), clock, properties.cursorLease(), metrics);
    }

    /** Polls only the sources that have an adapter: the unit refuses any other. */
    @Bean
    PollRegisteredCustomers pollRegisteredCustomers(
            IngestionStore store, FetchSourceForCustomer unit, ObjectProvider<TransactionSource> sources) {
        List<Source> wired = sources.orderedStream().map(TransactionSource::source).toList();
        return new PollRegisteredCustomers(store, unit, wired);
    }

    /**
     * {@code txagg.transaction.ingested.v1}, declared here because this service is its sole
     * producer (AD-5); the broker creates no topic on its own. Created at start-up by Spring
     * Boot's {@code KafkaAdmin}.
     */
    @Bean
    NewTopic transactionIngestedTopic(TopicProperties topic) {
        return TopicBuilder.name(Topics.TRANSACTION_INGESTED)
                .partitions(topic.partitions())
                .replicas(topic.replicationFactor())
                .build();
    }

    /**
     * The relay's template, the service's only one: the shared client settings of Spring Boot's
     * producer factory, plus a {@code max.block.ms} no longer than the relay's send timeout, so a
     * send that waits for broker metadata fails the batch instead of blocking it.
     */
    @Bean
    @SuppressWarnings("unchecked")
    KafkaTemplate<String, TransactionIngested> outboxKafkaTemplate(
            ProducerFactory<?, ?> producerFactory, OutboxProperties outbox) {
        return new KafkaTemplate<>(
                (ProducerFactory<String, TransactionIngested>) producerFactory,
                Map.of(ProducerConfig.MAX_BLOCK_MS_CONFIG, outbox.sendTimeout().toMillis()));
    }

    @Bean
    KafkaOutboxRelay outboxRelay(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            KafkaTemplate<String, TransactionIngested> outboxKafkaTemplate,
            Clock clock,
            OutboxProperties outbox) {
        return new KafkaOutboxRelay(
                jdbc, transactionManager, outboxKafkaTemplate, clock, outbox.batchSize(), outbox.sendTimeout(),
                outbox.maxAttempts());
    }

    /** The poll trigger; absent when {@code txagg.ingestion.scheduler.enabled=false}. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBooleanProperty(name = "txagg.ingestion.scheduler.enabled", matchIfMissing = true)
    static class SchedulerConfig {

        /** One execution per wired source, on threads of its own (not Spring Boot's scheduler). */
        @Bean
        PollScheduler pollScheduler(
                PollRegisteredCustomers poll,
                IngestionProperties properties,
                ObjectProvider<ObservationRegistry> observations) {
            return new PollScheduler(
                    poll, properties.pollInterval(), observations.getIfAvailable(() -> ObservationRegistry.NOOP));
        }
    }

    /** The relay trigger; absent when {@code txagg.outbox.relay.enabled=false}. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBooleanProperty(name = "txagg.outbox.relay.enabled", matchIfMissing = true)
    static class RelaySchedulerConfig {

        @Bean
        RelayScheduler relayScheduler(OutboxRelay relay) {
            return new RelayScheduler(relay);
        }
    }
}
