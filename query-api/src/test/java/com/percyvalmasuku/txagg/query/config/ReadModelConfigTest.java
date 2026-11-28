package com.percyvalmasuku.txagg.query.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.query.adapter.in.kafka.InvalidEventException;
import com.percyvalmasuku.txagg.telemetry.ListenerRecordMetrics;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.ConnectException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.SendResult;
import org.springframework.kafka.support.serializer.DeserializationException;

/**
 * The listener's real error handler, on stub templates, consumer and container: infrastructure
 * failures are never recovered however often they repeat, poison is dead-lettered at once.
 */
class ReadModelConfigTest {

    /** Far more attempts than any bounded back-off of this service would allow. */
    private static final int MANY_ATTEMPTS = 25;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final KafkaTemplate<Object, byte[]> bytes = template();
    private final KafkaTemplate<Object, Object> events = template();
    private final CommonErrorHandler handler = new ReadModelConfig().readModelErrorHandler(bytes, events, meters);
    private final Consumer<?, ?> consumer = mock(Consumer.class);
    // Not running: the handler's back-off sleep returns at once.
    private final MessageListenerContainer container = mock(MessageListenerContainer.class);
    private final ConsumerRecord<String, Object> consumed =
            new ConsumerRecord<>(Topics.TRANSACTION_INGESTED, 2, 41L, "customer", "event");

    @SuppressWarnings("unchecked")
    private static <V> KafkaTemplate<Object, V> template() {
        KafkaTemplate<Object, V> template = mock(KafkaTemplate.class);
        ProducerFactory<Object, V> factory = mock(ProducerFactory.class);
        when(factory.getConfigurationProperties()).thenReturn(Map.of());
        when(template.getProducerFactory()).thenReturn(factory);
        when(template.send(any(ProducerRecord.class))).thenAnswer(call -> {
            ProducerRecord<Object, V> sent = call.getArgument(0);
            RecordMetadata metadata = new RecordMetadata(
                    new TopicPartition(sent.topic(), sent.partition()), 0, 0, 0, 0, 0);
            return CompletableFuture.completedFuture(new SendResult<>(sent, metadata));
        });
        return template;
    }

    private void assertNeverRecovered(Exception failure) {
        for (int attempt = 1; attempt <= MANY_ATTEMPTS; attempt++) {
            assertThatThrownBy(() -> handler.handleRemaining(failure, List.of(consumed), consumer, container))
                    .as("attempt %d is retried: the record is sought back and the failure rethrown", attempt)
                    .isNotNull();
        }
        verify(consumer, times(MANY_ATTEMPTS)).seek(new TopicPartition(consumed.topic(), 2), 41L);
        verify(bytes, never()).send(any(ProducerRecord.class));
        verify(events, never()).send(any(ProducerRecord.class));
        assertThat(retried(Topics.TRANSACTION_INGESTED)).as("every failed delivery counted as retried")
                .isEqualTo(MANY_ATTEMPTS);
        assertThat(deadLettered(Topics.TRANSACTION_INGESTED)).isZero();
    }

    private double retried(String topic) {
        return meters.get(ListenerRecordMetrics.RETRIED).tag("topic", topic).counter().count();
    }

    private double deadLettered(String topic) {
        return meters.get(ListenerRecordMetrics.DEAD_LETTERED).tag("topic", topic).counter().count();
    }

    @Test
    void theRetryAndDeadLetterCountersExistAtZeroForBothTopicsWithTheTopicTagOnly() {
        for (String topic : List.of(Topics.TRANSACTION_INGESTED, Topics.TRANSACTION_CATEGORISED)) {
            assertThat(retried(topic)).isZero();
            assertThat(deadLettered(topic)).isZero();
        }
        assertThat(meters.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags())
                .extracting(Tag::getKey).containsExactly("topic"));
    }

    @Test
    void deserialisationFailureCausedByAnUnreachableRegistryIsRetriedWithoutLimit() {
        assertNeverRecovered(new DeserializationException(
                "failed to deserialize", new byte[] {0, 0, 0, 0, 4}, false, new RuntimeException(
                        new ConnectException("Connection refused"))));
    }

    @Test
    void databaseFailureIsRetriedWithoutLimit() {
        assertNeverRecovered(new ListenerExecutionFailedException(
                "listener failed", new DataAccessResourceFailureException("database down")));
    }

    /** A category code the taxonomy copy lacks yet (a newer categoriser): held until query-api has it. */
    @Test
    void categoryCodeRefusedByTheTaxonomyForeignKeyIsRetriedWithoutLimit() {
        assertNeverRecovered(new ListenerExecutionFailedException("listener failed",
                new DataIntegrityViolationException("violates foreign key constraint read_transaction_category_fk")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void invalidEventIsDeadLetteredAtOnceOnItsPartition() {
        handler.handleRemaining(
                new ListenerExecutionFailedException("listener failed", new InvalidEventException("amount must be positive")),
                List.of(consumed), consumer, container);

        ArgumentCaptor<ProducerRecord<Object, Object>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(events).send(sent.capture());
        assertThat(sent.getValue().topic()).isEqualTo(ReadModelConfig.INGESTED_DEAD_LETTER_TOPIC)
                .isEqualTo("txagg.transaction.ingested.v1.txagg.query.dlt");
        assertThat(sent.getValue().partition()).isEqualTo(2);
        assertThat(sent.getValue().value()).isEqualTo("event");
        verify(bytes, never()).send(any(ProducerRecord.class));
        assertThat(deadLettered(Topics.TRANSACTION_INGESTED)).isEqualTo(1);
        assertThat(retried(Topics.TRANSACTION_INGESTED)).as("poison is not retried").isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aCategorisedRecordIsDeadLetteredToTheCategorisedDeadLetterTopic() {
        ConsumerRecord<String, Object> categorised =
                new ConsumerRecord<>(Topics.TRANSACTION_CATEGORISED, 1, 7L, "customer", "event");

        handler.handleRemaining(
                new ListenerExecutionFailedException("listener failed", new InvalidEventException("categoryCode")),
                List.of(categorised), consumer, container);

        ArgumentCaptor<ProducerRecord<Object, Object>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(events).send(sent.capture());
        assertThat(sent.getValue().topic()).isEqualTo(ReadModelConfig.CATEGORISED_DEAD_LETTER_TOPIC)
                .isEqualTo("txagg.transaction.categorised.v1.txagg.query.dlt");
        assertThat(sent.getValue().partition()).isEqualTo(1);
        assertThat(deadLettered(Topics.TRANSACTION_CATEGORISED)).isEqualTo(1);
        assertThat(deadLettered(Topics.TRANSACTION_INGESTED)).isZero();
    }
}
