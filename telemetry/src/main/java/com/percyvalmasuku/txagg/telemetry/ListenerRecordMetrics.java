package com.percyvalmasuku.txagg.telemetry;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.RetryListener;

/**
 * The listener's retried and dead-lettered records as Micrometer counters, exported over OTLP with
 * the rest of the service's meters:
 *
 * <ul>
 *   <li>{@value #RETRIED}, tagged {@code topic}: failed deliveries that are retried (every failure
 *       but a poison record's);
 *   <li>{@value #DEAD_LETTERED}, tagged {@code topic}: records sent to the dead-letter topic.
 * </ul>
 *
 * <p>Both are registered at zero for every topic the listener consumes. The topic consumed is the
 * only tag: never a key, a value or any field of a record (AD-14).
 */
public final class ListenerRecordMetrics implements RetryListener {

    public static final String RETRIED = "txagg.listener.records.retried";
    public static final String DEAD_LETTERED = "txagg.listener.records.dead.lettered";
    public static final String TOPIC_TAG = "topic";

    private final Map<String, Counter> retriedByTopic = new TreeMap<>();
    private final Map<String, Counter> deadLetteredByTopic = new TreeMap<>();
    private final Predicate<Exception> poison;

    /**
     * @param topics the topics the listener consumes
     * @param poison the failures that are dead-lettered at once, never retried
     */
    public ListenerRecordMetrics(MeterRegistry registry, Collection<String> topics, Predicate<Exception> poison) {
        Objects.requireNonNull(registry, "registry");
        this.poison = Objects.requireNonNull(poison, "poison");
        for (String topic : topics) {
            retriedByTopic.put(topic, Counter.builder(RETRIED)
                    .description("Failed deliveries of consumed records that are retried, by topic")
                    .tag(TOPIC_TAG, topic)
                    .register(registry));
            deadLetteredByTopic.put(topic, Counter.builder(DEAD_LETTERED)
                    .description("Consumed records sent to the dead-letter topic, by topic")
                    .tag(TOPIC_TAG, topic)
                    .register(registry));
        }
    }

    @Override
    public void failedDelivery(ConsumerRecord<?, ?> consumed, Exception failure, int deliveryAttempt) {
        if (!poison.test(failure)) {
            increment(retriedByTopic, consumed.topic());
        }
    }

    /** {@code consumed} was sent to the dead-letter topic. */
    public void deadLettered(ConsumerRecord<?, ?> consumed) {
        increment(deadLetteredByTopic, consumed.topic());
    }

    private static void increment(Map<String, Counter> counters, String topic) {
        Counter counter = counters.get(topic);
        if (counter != null) {
            counter.increment();
        }
    }
}
