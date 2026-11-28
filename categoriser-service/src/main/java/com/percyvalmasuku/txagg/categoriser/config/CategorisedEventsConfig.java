package com.percyvalmasuku.txagg.categoriser.config;

import com.percyvalmasuku.txagg.categoriser.adapter.in.kafka.TransactionIngestedListener;
import com.percyvalmasuku.txagg.categoriser.domain.CategorisationChain;
import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.telemetry.ListenerRecordMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Consume, categorise, produce (AD-4, AD-5, AD-6): the listener of the ingested topic, the topics
 * this service declares as their sole producer, and the one error handler of the listener.
 *
 * <p>A record no retry can fix (see {@link PoisonRecords}) goes at once to the dead-letter topic,
 * on its own partition, and consumption goes on. Every other failure (registry or broker out of
 * reach, a produce never acknowledged) is retried with exponential backoff and no limit: the
 * partition waits and nothing is dead-lettered. Retried deliveries and dead-lettered records are
 * counted by topic ({@link ListenerRecordMetrics}).
 *
 * <p>Tracing (AD-14): the listener is observed ({@code spring.kafka.listener.observation-enabled}),
 * so its consume span continues the trace of the record's {@code traceparent}; the categorised and
 * dead-letter templates are observed too, so what they produce carries that trace on.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CategorisedEventsProperties.class)
public class CategorisedEventsConfig {

    /** Where ingested records the categoriser cannot use go; nothing consumes it in this build. */
    public static final String DEAD_LETTER_TOPIC =
            Topics.TRANSACTION_INGESTED + "." + TransactionIngestedListener.GROUP_ID + ".dlt";

    /** The longest pause between two attempts; below {@code max.poll.interval.ms}, so no rebalance. */
    static final Duration MAX_RETRY_INTERVAL = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(CategorisedEventsConfig.class);

    @Bean
    NewTopic transactionCategorisedTopic(CategorisedEventsProperties kafka) {
        return topic(Topics.TRANSACTION_CATEGORISED, kafka);
    }

    @Bean
    NewTopic categoriserDeadLetterTopic(CategorisedEventsProperties kafka) {
        return topic(DEAD_LETTER_TOPIC, kafka);
    }

    /**
     * The shared producer settings; only how long a send may block is set here (not a shared key).
     * Observed: the produce is a span of the consume's trace, and the record carries it on.
     */
    @Bean
    KafkaTemplate<String, TransactionCategorised> categorisedEventTemplate(
            ProducerFactory<?, ?> producerFactory,
            CategorisedEventsProperties kafka,
            ObjectProvider<ObservationRegistry> observations) {
        return template(producerFactory, Map.of(ProducerConfig.MAX_BLOCK_MS_CONFIG, kafka.sendTimeout().toMillis()),
                registry(observations));
    }

    @Bean
    TransactionIngestedListener transactionIngestedListener(
            CategorisationChain chain,
            @Qualifier("categorisedEventTemplate") KafkaTemplate<String, TransactionCategorised> categorisedEventTemplate,
            CategorisedEventsProperties kafka,
            Clock clock,
            MeterRegistry meters,
            ObjectProvider<ObservationRegistry> observations) {
        return new TransactionIngestedListener(
                chain, categorisedEventTemplate, kafka.sendTimeout(), clock, meters, registry(observations));
    }

    @Bean
    CommonErrorHandler categoriserErrorHandler(
            ProducerFactory<?, ?> producerFactory,
            MeterRegistry meters,
            ObjectProvider<ObservationRegistry> observations) {
        ObservationRegistry observationRegistry = registry(observations);
        ListenerRecordMetrics metrics = new ListenerRecordMetrics(
                meters, List.of(Topics.TRANSACTION_INGESTED), PoisonRecords::isPoison);
        // An undeserialisable record is dead-lettered as its original bytes, a record without a value
        // without one, and an invalid event through the shared Avro serializer, as it was consumed.
        KafkaOperations<Object, Object> asConsumed = template(producerFactory, Map.of(), observationRegistry);
        KafkaOperations<Object, Object> asBytes = template(
                producerFactory, Map.of(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class),
                observationRegistry);
        DeadLetterPublishingRecoverer deadLetters = new DeadLetterPublishingRecoverer(
                (ProducerRecord<?, ?> outgoing) ->
                        outgoing.value() == null || outgoing.value() instanceof byte[] ? asBytes : asConsumed,
                (consumed, failure) -> new TopicPartition(DEAD_LETTER_TOPIC, consumed.partition()));

        DefaultErrorHandler handler = new DefaultErrorHandler(
                (consumed, failure) -> {
                    deadLetters.accept(consumed, failure);
                    metrics.deadLettered(consumed);
                    // Where the record was and why; the key is the customer id, the value is never logged.
                    log.atWarn()
                            .setMessage("Ingested record dead-lettered")
                            .addKeyValue("customerId", consumed.key())
                            .addKeyValue("reason", PoisonRecords.reason(failure))
                            .addKeyValue("partition", consumed.partition())
                            .addKeyValue("offset", consumed.offset())
                            .log();
                },
                retryForever());
        // The handler's own not-retryable list is replaced by the back-off function below.
        handler.setClassifications(Map.of(), true);
        handler.setBackOffFunction((consumed, failure) ->
                PoisonRecords.isPoison(failure) ? new FixedBackOff(0, 0) : null);
        handler.setRetryListeners(metrics);
        return handler;
    }

    /** 1 s, then doubling to at most 30 s between attempts, without end. */
    static BackOff retryForever() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000, 2);
        backOff.setMaxInterval(MAX_RETRY_INTERVAL.toMillis());
        backOff.setMaxElapsedTime(Long.MAX_VALUE);
        backOff.setMaxAttempts(Long.MAX_VALUE);
        return backOff;
    }

    private static NewTopic topic(String name, CategorisedEventsProperties kafka) {
        return TopicBuilder.name(name).partitions(kafka.partitions()).replicas(kafka.replicationFactor()).build();
    }

    /**
     * A template on the shared producer settings, with {@code overrides} for this template only. A
     * failed send is logged without the record's value, which holds the description (NFR5).
     */
    static <K, V> KafkaTemplate<K, V> template(ProducerFactory<?, ?> producerFactory, Map<String, Object> overrides) {
        return template(producerFactory, overrides, ObservationRegistry.NOOP);
    }

    /**
     * As {@link #template(ProducerFactory, Map)}, observed in {@code observations}: each send is a
     * span of the current trace, and the record's {@code traceparent} header names it.
     */
    @SuppressWarnings("unchecked")
    static <K, V> KafkaTemplate<K, V> template(
            ProducerFactory<?, ?> producerFactory, Map<String, Object> overrides, ObservationRegistry observations) {
        KafkaTemplate<K, V> template = new KafkaTemplate<>((ProducerFactory<K, V>) producerFactory, overrides);
        LoggingProducerListener<K, V> failures = new LoggingProducerListener<>();
        failures.setIncludeContents(false);
        template.setProducerListener(failures);
        template.setObservationEnabled(true);
        template.setObservationRegistry(observations);
        return template;
    }

    private static ObservationRegistry registry(ObjectProvider<ObservationRegistry> observations) {
        return observations.getIfAvailable(() -> ObservationRegistry.NOOP);
    }
}
