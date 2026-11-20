package com.percyvalmasuku.txagg.categoriser.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.kiota.ApiExceptionBuilder;
import com.percyvalmasuku.txagg.categoriser.adapter.in.kafka.InvalidEventException;
import io.netty.channel.ConnectTimeoutException;
import java.io.EOFException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.serializer.DeserializationException;

/** Dead-lettered only when no retry can help (AD-6). */
class PoisonRecordsTest {

    private static Exception thrownByTheListener(Throwable cause) {
        return new ListenerExecutionFailedException("listener failed", cause);
    }

    private static DeserializationException notDeserialised(Throwable cause) {
        return new DeserializationException("cannot deserialize", new byte[] {0, 1}, false, cause);
    }

    private static RuntimeException registryAnswered(int status) {
        return new RuntimeException(new ApiExceptionBuilder().withMessage("registry").withResponseStatusCode(status).build());
    }

    @Test
    void anInvalidEventIsPoisonAndItsReasonNamesTheFieldOnly() {
        Exception failure = thrownByTheListener(new InvalidEventException("customerId is not a lower-case UUID"));

        assertThat(PoisonRecords.isPoison(failure)).isTrue();
        assertThat(PoisonRecords.reason(failure)).isEqualTo("customerId is not a lower-case UUID");
    }

    @Test
    void aCorruptOrTruncatedValueIsPoison() {
        DeserializationException magicByte = notDeserialised(new IllegalStateException("Unknown magic byte!"));
        DeserializationException truncated = notDeserialised(new UncheckedIOException(new EOFException("short")));

        assertThat(PoisonRecords.isPoison(thrownByTheListener(magicByte))).isTrue();
        assertThat(PoisonRecords.isPoison(truncated)).isTrue();
        assertThat(PoisonRecords.reason(magicByte)).isEqualTo("not deserialisable: java.lang.IllegalStateException");
    }

    @Test
    void aSchemaIdTheRegistryDoesNotKnowIsPoison() {
        assertThat(PoisonRecords.isPoison(notDeserialised(registryAnswered(404)))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 401, 403, 408, 429, 500, 503})
    void aRegistryThatDoesNotAnswerForTheRecordIsRetried(int status) {
        assertThat(PoisonRecords.isPoison(notDeserialised(registryAnswered(status)))).isFalse();
    }

    @Test
    void aRegistryOutOfReachIsRetried() {
        assertThat(PoisonRecords.isPoison(notDeserialised(new RuntimeException(new ConnectException("refused")))))
                .isFalse();
        assertThat(PoisonRecords.isPoison(notDeserialised(new TimeoutException("registry")))).isFalse();
        assertThat(PoisonRecords.isPoison(notDeserialised(new ConnectTimeoutException("registry")))).isFalse();
    }

    @Test
    void aProduceThatIsNotAcknowledgedIsRetried() {
        Exception notAcknowledged = thrownByTheListener(new TimeoutException("no acknowledgement"));
        Exception failedSend = thrownByTheListener(new ExecutionException(new KafkaException("broker down")));

        assertThat(PoisonRecords.isPoison(notAcknowledged)).isFalse();
        assertThat(PoisonRecords.isPoison(failedSend)).isFalse();
        assertThat(PoisonRecords.reason(failedSend))
                .isEqualTo("org.springframework.kafka.listener.ListenerExecutionFailedException");
    }

    @Test
    void aSelfCausedExceptionEndsTheWalk() {
        assertThat(PoisonRecords.isPoison(new IllegalStateException("alone"))).isFalse();
        assertThat(PoisonRecords.registryOutage(null)).isFalse();
    }
}
