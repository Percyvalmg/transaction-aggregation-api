package com.percyvalmasuku.txagg.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

class ListenerRecordMetricsTest {

    private static final String TOPIC = "txagg.example.v1";

    /** A failure the listener dead-letters at once. */
    private static final class PoisonException extends RuntimeException {
        PoisonException() {
            super("poison");
        }
    }

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ListenerRecordMetrics metrics = new ListenerRecordMetrics(
            registry, List.of(TOPIC), failure -> failure.getCause() instanceof PoisonException);
    private final ConsumerRecord<String, Object> consumed =
            new ConsumerRecord<>(TOPIC, 0, 3L, "customer", "Synthetic purchase");

    private double count(String name) {
        return registry.get(name).tag("topic", TOPIC).counter().count();
    }

    @Test
    void bothCountersExistAtZeroTaggedWithTheTopicOnly() {
        assertThat(count(ListenerRecordMetrics.RETRIED)).isZero();
        assertThat(count(ListenerRecordMetrics.DEAD_LETTERED)).isZero();
        assertThat(registry.getMeters()).allSatisfy(meter ->
                assertThat(meter.getId().getTags()).extracting(Tag::getKey).containsExactly("topic"));
    }

    @Test
    void aFailedDeliveryThatIsRetriedCountsOnceAndAPoisonRecordNever() {
        metrics.failedDelivery(consumed, new ListenerExecutionFailedException("broker down"), 1);
        metrics.failedDelivery(consumed, new ListenerExecutionFailedException(
                "listener failed", new PoisonException()), 1);

        assertThat(count(ListenerRecordMetrics.RETRIED)).isEqualTo(1);
    }

    @Test
    void aDeadLetteredRecordCountsOnItsTopic() {
        metrics.deadLettered(consumed);

        assertThat(count(ListenerRecordMetrics.DEAD_LETTERED)).isEqualTo(1);
    }
}
