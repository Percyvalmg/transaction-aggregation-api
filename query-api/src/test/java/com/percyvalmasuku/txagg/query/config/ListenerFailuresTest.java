package com.percyvalmasuku.txagg.query.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.kiota.ApiExceptionBuilder;
import com.percyvalmasuku.txagg.query.adapter.in.kafka.InvalidEventException;
import java.io.EOFException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.BufferUnderflowException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.serializer.DeserializationException;

/** The failure shapes observed from Apicurio 3.3.4's deserializer, the database and the listener. */
class ListenerFailuresTest {

    private static DeserializationException deserialization(Throwable cause) {
        return new DeserializationException("failed to deserialize", new byte[] {1, 2}, false, cause);
    }

    private static Exception fromListener(Throwable cause) {
        return new ListenerExecutionFailedException("listener failed", cause);
    }

    @Test
    void invalidEventIsPoisonWhereverItIsInTheChain() {
        assertThat(ListenerFailures.isPoison(new InvalidEventException("amount must be positive"))).isTrue();
        assertThat(ListenerFailures.isPoison(fromListener(new InvalidEventException("record has no value")))).isTrue();
    }

    @Test
    void recordThatIsNotApicurioFramedIsPoison() {
        assertThat(ListenerFailures.isPoison(deserialization(new IllegalStateException("Unknown magic byte!")))).isTrue();
        assertThat(ListenerFailures.isPoison(deserialization(new BufferUnderflowException()))).isTrue();
    }

    @Test
    void truncatedAvroIsPoisonThoughItIsAnIoFailure() {
        UncheckedIOException truncated = new UncheckedIOException(new EOFException("Attempted to read 36 bytes"));

        assertThat(ListenerFailures.isPoison(deserialization(truncated))).isTrue();
    }

    @Test
    void schemaIdTheRegistryDoesNotKnowIsPoison() {
        RuntimeException notFound = new RuntimeException(
                new ApiExceptionBuilder().withMessage("not found").withResponseStatusCode(404).build());

        assertThat(ListenerFailures.isPoison(deserialization(notFound))).isTrue();
    }

    @Test
    void unreachableRegistryIsRetried() {
        RuntimeException refused = new RuntimeException(new RuntimeException(
                new ExecutionException(new ConnectException("Connection refused"))));

        assertThat(ListenerFailures.isPoison(deserialization(refused))).isFalse();
        assertThat(ListenerFailures.isPoison(deserialization(new SocketTimeoutException()))).isFalse();
        assertThat(ListenerFailures.isPoison(deserialization(new TimeoutException()))).isFalse();
    }

    @Test
    void registryServerErrorIsRetried() {
        RuntimeException unavailable = new RuntimeException(
                new ApiExceptionBuilder().withMessage("unavailable").withResponseStatusCode(503).build());

        assertThat(ListenerFailures.isPoison(deserialization(unavailable))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 408, 429})
    void registryAuthTimeoutAndThrottlingAreRetried(int status) {
        RuntimeException refused = new RuntimeException(
                new ApiExceptionBuilder().withMessage("refused").withResponseStatusCode(status).build());

        assertThat(ListenerFailures.isPoison(deserialization(refused))).isFalse();
    }

    @Test
    void databaseAndOtherFailuresAreRetried() {
        assertThat(ListenerFailures.isPoison(fromListener(new DataAccessResourceFailureException("down")))).isFalse();
        assertThat(ListenerFailures.isPoison(fromListener(new IllegalStateException("bug")))).isFalse();
    }

    @Test
    void reasonNamesTheFieldOrTheFailureClassNeverTheValue() {
        assertThat(ListenerFailures.reason(fromListener(new InvalidEventException("currency must be three upper-case letters"))))
                .isEqualTo("currency must be three upper-case letters");
        assertThat(ListenerFailures.reason(deserialization(new IllegalStateException("Unknown magic byte!"))))
                .isEqualTo("not deserialisable (java.lang.IllegalStateException)");
    }
}
