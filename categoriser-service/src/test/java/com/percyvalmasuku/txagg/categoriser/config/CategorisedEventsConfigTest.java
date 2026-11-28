package com.percyvalmasuku.txagg.categoriser.config;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.telemetry.ListenerRecordMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.Callback;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.Serializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOffExecution;

/** Topic names, retry pacing, the error handler's counters, failed-send logging and the bounds of the Kafka settings this service owns. */
@ExtendWith(OutputCaptureExtension.class)
class CategorisedEventsConfigTest {

    @Test
    void theDeadLetterTopicIsNamedAfterTheIngestedTopicAndTheConsumerGroup() {
        assertThat(CategorisedEventsConfig.DEAD_LETTER_TOPIC)
                .isEqualTo("txagg.transaction.ingested.v1.txagg.categoriser.dlt");
    }

    @Test
    void retriesDoubleFromOneSecondToThirtyAndNeverStop() {
        BackOffExecution execution = CategorisedEventsConfig.retryForever().start();

        assertThat(execution.nextBackOff()).isEqualTo(1_000);
        assertThat(execution.nextBackOff()).isEqualTo(2_000);
        for (int attempt = 0; attempt < 10_000; attempt++) {
            assertThat(execution.nextBackOff()).isBetween(4_000L, 30_000L);
        }
        assertThat(execution.nextBackOff()).isEqualTo(30_000);
    }

    @Test
    void aFailedSendIsLoggedWithoutTheRecordValue(CapturedOutput output) {
        KafkaTemplate<String, String> template = CategorisedEventsConfig.template(
                new DefaultKafkaProducerFactory<>(Map.of()), Map.of());
        @SuppressWarnings("unchecked")
        ProducerListener<String, String> listener =
                (ProducerListener<String, String>) ReflectionTestUtils.getField(template, "producerListener");

        listener.onError(new ProducerRecord<>("topic", "customer-key", "Mzansi Property | Monthly RENT"), null,
                new IllegalStateException("broker down"));

        assertThat(output.getAll()).contains("Exception thrown when sending a message").doesNotContain("Mzansi");
    }

    /**
     * The real error handler on a stub producer factory, consumer and container: a transient failure
     * is counted retried, a poison record dead-lettered and never retried.
     */
    @Test
    @SuppressWarnings("unchecked")
    void theErrorHandlerCountsATransientFailureRetriedAndAPoisonRecordDeadLettered() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        List<ProducerRecord<Object, Object>> sent = new ArrayList<>();
        ProducerFactory<Object, Object> producers = mock(ProducerFactory.class);
        when(producers.getConfigurationProperties()).thenReturn(Map.of());
        when(producers.copyWithConfigurationOverride(any())).thenReturn(producers);
        Serializer<Object> serializer = (topic, data) -> data == null ? null : data.toString().getBytes(UTF_8);
        when(producers.createProducer()).thenAnswer(_ -> new MockProducer<>(true, null, serializer, serializer) {
            @Override
            public synchronized Future<RecordMetadata> send(ProducerRecord<Object, Object> outgoing, Callback callback) {
                sent.add(outgoing);
                return super.send(outgoing, callback);
            }
        });
        CommonErrorHandler handler = new CategorisedEventsConfig().categoriserErrorHandler(
                producers, meters, new StaticListableBeanFactory().getBeanProvider(ObservationRegistry.class));
        Consumer<?, ?> consumer = mock(Consumer.class);
        // Not running: the handler's back-off sleep returns at once.
        MessageListenerContainer container = mock(MessageListenerContainer.class);
        ConsumerRecord<String, Object> transientFailure =
                new ConsumerRecord<>(Topics.TRANSACTION_INGESTED, 2, 41L, "customer", "event");
        ConsumerRecord<String, Object> poison = new ConsumerRecord<>(Topics.TRANSACTION_INGESTED, 1, 7L, "customer", null);

        assertThatThrownBy(() -> handler.handleRemaining(new ListenerExecutionFailedException("listener failed",
                        new DataAccessResourceFailureException("database down")),
                List.of(transientFailure), consumer, container))
                .as("a transient failure is retried: the record is sought back and the failure rethrown")
                .isNotNull();
        handler.handleRemaining(new DeserializationException("not an Avro record", new byte[] {1, 2, 3}, false,
                        new IllegalArgumentException("unknown magic byte")),
                List.of(poison), consumer, container);

        assertThat(sent).extracting(ProducerRecord::topic).containsExactly(CategorisedEventsConfig.DEAD_LETTER_TOPIC);
        assertThat(meters.get(ListenerRecordMetrics.RETRIED).tag("topic", Topics.TRANSACTION_INGESTED).counter()
                .count()).as("the transient failure only").isEqualTo(1);
        assertThat(meters.get(ListenerRecordMetrics.DEAD_LETTERED).tag("topic", Topics.TRANSACTION_INGESTED).counter()
                .count()).isEqualTo(1);
    }

    @Test
    void kafkaPropertiesRefuseValuesThatCannotWork() {
        Duration thirtySeconds = Duration.ofSeconds(30);
        Duration overAMinute = Duration.ofSeconds(61);

        assertThat(new CategorisedEventsProperties(3, (short) 1, thirtySeconds).sendTimeout())
                .hasSeconds(30);
        assertThatThrownBy(() -> new CategorisedEventsProperties(0, (short) 1, thirtySeconds))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CategorisedEventsProperties(3, (short) 0, thirtySeconds))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CategorisedEventsProperties(3, (short) 1, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CategorisedEventsProperties(3, (short) 1, overAMinute))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CategorisedEventsProperties(3, (short) 1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
