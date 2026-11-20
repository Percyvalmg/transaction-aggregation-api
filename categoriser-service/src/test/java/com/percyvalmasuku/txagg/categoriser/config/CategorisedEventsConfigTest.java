package com.percyvalmasuku.txagg.categoriser.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOffExecution;

/** Topic names, retry pacing, failed-send logging and the bounds of the Kafka settings this service owns. */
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
