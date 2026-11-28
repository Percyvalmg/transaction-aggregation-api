package com.percyvalmasuku.txagg.query.config;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.query.adapter.in.kafka.ReadModelListener;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.DailyRollupStore;
import com.percyvalmasuku.txagg.query.application.ReadModelStore;
import com.percyvalmasuku.txagg.telemetry.ListenerRecordMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Wires the read-model projection (AD-6, AD-9): the one writer {@link ApplyTransition}, the
 * listener of {@code txagg.transaction.ingested.v1} and {@code txagg.transaction.categorised.v1},
 * the two dead-letter topics this service declares, and the one error handler of both listeners.
 *
 * <p>The error handler sends a record that can never be applied (undeserialisable or invalid) to
 * the dead-letter topic of its topic at once, on the partition of the record, and consumption goes
 * on. Any other failure, such as the database, the registry or the broker being down, is retried with
 * exponential backoff and no limit: the partition is held and nothing is dead-lettered. Retried
 * deliveries and dead-lettered records are counted by topic ({@link ListenerRecordMetrics}).
 *
 * <p>Tracing (AD-14): both listeners are observed ({@code spring.kafka.listener.observation-enabled}),
 * so each projection is a span of the trace in the record's {@code traceparent}; the dead-letter
 * templates are observed too, so a dead letter carries that trace on.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ReadModelProperties.class, TopicProperties.class})
public class ReadModelConfig {

    private static final Logger log = LoggerFactory.getLogger(ReadModelConfig.class);

    /** Where ingested records the read model cannot apply go; nothing consumes it in this build. */
    public static final String INGESTED_DEAD_LETTER_TOPIC = deadLetterTopic(Topics.TRANSACTION_INGESTED);

    /** Where categorised records the read model cannot apply go; nothing consumes it in this build. */
    public static final String CATEGORISED_DEAD_LETTER_TOPIC = deadLetterTopic(Topics.TRANSACTION_CATEGORISED);

    static final Duration FIRST_RETRY = Duration.ofSeconds(1);
    /** Below {@code max.poll.interval.ms} (5 minutes): a held partition never causes a rebalance. */
    static final Duration LONGEST_RETRY = Duration.ofSeconds(30);

    /** {@code txagg.business-zone}, for the API: {@code transactedAt} is shown at its offset. */
    @Bean
    ZoneId businessZone(ReadModelProperties properties) {
        return properties.businessZone();
    }

    @Bean
    ApplyTransition applyTransition(
            ReadModelStore store, DailyRollupStore rollups, PlatformTransactionManager transactionManager) {
        return new ApplyTransition(store, rollups, new TransactionTemplate(transactionManager));
    }

    @Bean
    ReadModelListener readModelListener(
            ApplyTransition applyTransition,
            ReadModelProperties properties,
            ObjectProvider<ObservationRegistry> observations) {
        return new ReadModelListener(applyTransition, properties.businessZone(), registry(observations));
    }

    /**
     * {@code txagg.transaction.ingested.v1.txagg.query.dlt}, declared here because this service is
     * its sole producer. Created at start-up by Spring Boot's {@code KafkaAdmin}.
     */
    @Bean
    NewTopic transactionIngestedDeadLetterTopic(TopicProperties topic) {
        return deadLetterTopic(INGESTED_DEAD_LETTER_TOPIC, topic);
    }

    /** {@code txagg.transaction.categorised.v1.txagg.query.dlt}, likewise. */
    @Bean
    NewTopic transactionCategorisedDeadLetterTopic(TopicProperties topic) {
        return deadLetterTopic(CATEGORISED_DEAD_LETTER_TOPIC, topic);
    }

    private static NewTopic deadLetterTopic(String name, TopicProperties topic) {
        return TopicBuilder.name(name)
                .partitions(topic.partitions())
                .replicas(topic.replicationFactor())
                .build();
    }

    /** {@code <topic>.<group>.dlt}, the name of a consumer's dead-letter topic (AD-6). */
    static String deadLetterTopic(String topic) {
        return topic + "." + ReadModelListener.GROUP_ID + ".dlt";
    }

    /**
     * Dead letters of undeserialisable records: their original bytes, as they were on the topic.
     * The shared producer settings, with only the value serializer replaced.
     */
    @Bean
    KafkaTemplate<Object, byte[]> deadLetterBytesTemplate(ProducerFactory<?, ?> producerFactory) {
        return observed(new KafkaTemplate<>(
                cast(producerFactory),
                Map.of(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class)));
    }

    /** Dead letters of invalid events: the event as consumed, through the shared Avro serializer. */
    @Bean
    KafkaTemplate<Object, Object> deadLetterEventTemplate(ProducerFactory<?, ?> producerFactory) {
        return observed(new KafkaTemplate<>(cast(producerFactory)));
    }

    /** Observed: the template, a bean, takes the context's observation registry once the context is ready. */
    private static <K, V> KafkaTemplate<K, V> observed(KafkaTemplate<K, V> template) {
        template.setObservationEnabled(true);
        return template;
    }

    @Bean
    CommonErrorHandler readModelErrorHandler(
            KafkaTemplate<Object, byte[]> deadLetterBytesTemplate,
            KafkaTemplate<Object, Object> deadLetterEventTemplate,
            MeterRegistry meters) {
        ListenerRecordMetrics metrics = new ListenerRecordMetrics(
                meters, List.of(Topics.TRANSACTION_INGESTED, Topics.TRANSACTION_CATEGORISED),
                ListenerFailures::isPoison);
        // A record with no value matches no class: the first template, whose serializer passes null on.
        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, deadLetterBytesTemplate);
        templates.put(Object.class, deadLetterEventTemplate);
        DeadLetterPublishingRecoverer deadLetters =
                new DeadLetterPublishingRecoverer(templates, ReadModelConfig::deadLetterPartition);
        ConsumerRecordRecoverer recoverer = (consumed, failure) -> {
            deadLetters.accept(consumed, failure);
            metrics.deadLettered(consumed);
            // The key is the customer id; the value is never logged (NFR5).
            log.atWarn()
                    .setMessage("Record sent to the dead-letter topic")
                    .addKeyValue("reason", ListenerFailures.reason(failure))
                    .addKeyValue("customerId", consumed.key())
                    .addKeyValue("topic", consumed.topic())
                    .addKeyValue("partition", consumed.partition())
                    .addKeyValue("offset", consumed.offset())
                    .log();
        };

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, unlimitedBackOff());
        // Every failure is retryable to the handler; the back-off function decides which are not.
        handler.setClassifications(Map.of(), true);
        handler.setBackOffFunction((consumed, failure) ->
                ListenerFailures.isPoison(failure) ? new FixedBackOff(0, 0) : null);
        handler.setRetryListeners(metrics);
        return handler;
    }

    private static ObservationRegistry registry(ObjectProvider<ObservationRegistry> observations) {
        return observations.getIfAvailable(() -> ObservationRegistry.NOOP);
    }

    /** 1 s, 2 s, 4 s … up to 30 s between attempts, for as long as it takes. */
    static ExponentialBackOff unlimitedBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(FIRST_RETRY.toMillis(), 2.0);
        backOff.setMaxInterval(LONGEST_RETRY.toMillis());
        backOff.setMaxElapsedTime(Long.MAX_VALUE);
        backOff.setMaxAttempts(Long.MAX_VALUE);
        return backOff;
    }

    /**
     * The dead letter goes to the dead-letter topic of its record's topic and keeps the record's
     * partition: each dead-letter topic has as many partitions as its source.
     */
    static TopicPartition deadLetterPartition(ConsumerRecord<?, ?> consumed, Exception failure) {
        return new TopicPartition(deadLetterTopic(consumed.topic()), consumed.partition());
    }

    @SuppressWarnings("unchecked")
    private static <K, V> ProducerFactory<K, V> cast(ProducerFactory<?, ?> producerFactory) {
        return (ProducerFactory<K, V>) producerFactory;
    }
}
