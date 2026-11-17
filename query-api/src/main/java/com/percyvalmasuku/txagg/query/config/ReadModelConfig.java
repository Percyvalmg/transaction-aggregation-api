package com.percyvalmasuku.txagg.query.config;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.query.adapter.in.kafka.TransactionIngestedListener;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.ReadModelStore;
import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * listener of {@code txagg.transaction.ingested.v1}, the dead-letter topic this service declares,
 * and the listener's error handler.
 *
 * <p>The error handler sends a record that can never be applied (undeserialisable or invalid) to
 * the dead-letter topic at once, on the partition of the record, and consumption goes on. Any other
 * failure, such as the database, the registry or the broker being down, is retried with
 * exponential backoff and no limit: the partition is held and nothing is dead-lettered.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ReadModelProperties.class, TopicProperties.class})
public class ReadModelConfig {

    private static final Logger log = LoggerFactory.getLogger(ReadModelConfig.class);

    /** Where records the read model cannot apply go; nothing consumes it in this build. */
    public static final String DEAD_LETTER_TOPIC = Topics.TRANSACTION_INGESTED + "." + TransactionIngestedListener.GROUP_ID + ".dlt";

    static final Duration FIRST_RETRY = Duration.ofSeconds(1);
    /** Below {@code max.poll.interval.ms} (5 minutes): a held partition never causes a rebalance. */
    static final Duration LONGEST_RETRY = Duration.ofSeconds(30);

    /** {@code txagg.business-zone}, for the API: {@code transactedAt} is shown at its offset. */
    @Bean
    ZoneId businessZone(ReadModelProperties properties) {
        return properties.businessZone();
    }

    @Bean
    ApplyTransition applyTransition(ReadModelStore store, PlatformTransactionManager transactionManager) {
        return new ApplyTransition(store, new TransactionTemplate(transactionManager));
    }

    @Bean
    TransactionIngestedListener transactionIngestedListener(
            ApplyTransition applyTransition, ReadModelProperties properties) {
        return new TransactionIngestedListener(applyTransition, properties.businessZone());
    }

    /**
     * {@code txagg.transaction.ingested.v1.txagg.query.dlt}, declared here because this service is
     * its sole producer. Created at start-up by Spring Boot's {@code KafkaAdmin}.
     */
    @Bean
    NewTopic transactionIngestedDeadLetterTopic(TopicProperties topic) {
        return TopicBuilder.name(DEAD_LETTER_TOPIC)
                .partitions(topic.partitions())
                .replicas(topic.replicationFactor())
                .build();
    }

    /**
     * Dead letters of undeserialisable records: their original bytes, as they were on the topic.
     * The shared producer settings, with only the value serializer replaced.
     */
    @Bean
    KafkaTemplate<Object, byte[]> deadLetterBytesTemplate(ProducerFactory<?, ?> producerFactory) {
        return new KafkaTemplate<>(
                cast(producerFactory),
                Map.of(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class));
    }

    /** Dead letters of invalid events: the event as consumed, through the shared Avro serializer. */
    @Bean
    KafkaTemplate<Object, Object> deadLetterEventTemplate(ProducerFactory<?, ?> producerFactory) {
        return new KafkaTemplate<>(cast(producerFactory));
    }

    @Bean
    CommonErrorHandler readModelErrorHandler(
            KafkaTemplate<Object, byte[]> deadLetterBytesTemplate,
            KafkaTemplate<Object, Object> deadLetterEventTemplate) {
        // A record with no value matches no class: the first template, whose serializer passes null on.
        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, deadLetterBytesTemplate);
        templates.put(Object.class, deadLetterEventTemplate);
        DeadLetterPublishingRecoverer deadLetters =
                new DeadLetterPublishingRecoverer(templates, ReadModelConfig::deadLetterPartition);
        ConsumerRecordRecoverer recoverer = (consumed, failure) -> {
            deadLetters.accept(consumed, failure);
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
        return handler;
    }

    /** 1 s, 2 s, 4 s … up to 30 s between attempts, for as long as it takes. */
    static ExponentialBackOff unlimitedBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(FIRST_RETRY.toMillis(), 2.0);
        backOff.setMaxInterval(LONGEST_RETRY.toMillis());
        backOff.setMaxElapsedTime(Long.MAX_VALUE);
        backOff.setMaxAttempts(Long.MAX_VALUE);
        return backOff;
    }

    /** The dead letter keeps the partition of its record: both topics have the same partition count. */
    static TopicPartition deadLetterPartition(ConsumerRecord<?, ?> consumed, Exception failure) {
        return new TopicPartition(DEAD_LETTER_TOPIC, consumed.partition());
    }

    @SuppressWarnings("unchecked")
    private static <K, V> ProducerFactory<K, V> cast(ProducerFactory<?, ?> producerFactory) {
        return (ProducerFactory<K, V>) producerFactory;
    }
}
