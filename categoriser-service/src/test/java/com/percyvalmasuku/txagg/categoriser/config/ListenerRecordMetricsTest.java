package com.percyvalmasuku.txagg.categoriser.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.categoriser.adapter.in.kafka.InvalidEventException;
import com.percyvalmasuku.txagg.contracts.Topics;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

class ListenerRecordMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ListenerRecordMetrics metrics = new ListenerRecordMetrics(
            registry, List.of(Topics.TRANSACTION_INGESTED), PoisonRecords::isPoison);
    private final ConsumerRecord<String, Object> consumed =
            new ConsumerRecord<>(Topics.TRANSACTION_INGESTED, 0, 3L, "customer", "Synthetic purchase");

    private double count(String name) {
        return registry.get(name).tag("topic", Topics.TRANSACTION_INGESTED).counter().count();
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
                "listener failed", new InvalidEventException("amount")), 1);

        assertThat(count(ListenerRecordMetrics.RETRIED)).isEqualTo(1);
    }

    @Test
    void aDeadLetteredRecordCountsOnItsTopic() {
        metrics.deadLettered(consumed);

        assertThat(count(ListenerRecordMetrics.DEAD_LETTERED)).isEqualTo(1);
    }
}
