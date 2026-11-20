package com.percyvalmasuku.txagg.ingestion.adapter.out.source;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class SourceFailureReasonsTest {

    private final SourceFailureReasons reasons = new SourceFailureReasons();

    @Test
    void aBreakerOrBulkheadRefusalAnywhereInTheChainIsRejected() {
        CallNotPermittedException open = CallNotPermittedException.createCallNotPermittedException(
                CircuitBreaker.ofDefaults("card"));
        BulkheadFullException full = BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("card"));

        assertThat(reasons.reasonOf(open)).isEqualTo(SyncFailureReason.REJECTED);
        assertThat(reasons.reasonOf(new IllegalStateException("wrapped", full))).isEqualTo(SyncFailureReason.REJECTED);
    }

    @Test
    void aTimeoutIsTimeout() {
        assertThat(reasons.reasonOf(new SourceTimeoutException("the card source could not be read")))
                .isEqualTo(SyncFailureReason.TIMEOUT);
    }

    @Test
    void anythingElseIsSourceUnavailable() {
        assertThat(reasons.reasonOf(new IllegalStateException("the card source answered 503")))
                .isEqualTo(SyncFailureReason.SOURCE_UNAVAILABLE);
        assertThat(reasons.reasonOf(new NonTransientSourceException("the card source answered 400")))
                .isEqualTo(SyncFailureReason.SOURCE_UNAVAILABLE);
    }

    @Test
    void aCyclicCauseChainEnds() {
        IllegalStateException a = new IllegalStateException("a");
        IllegalStateException b = new IllegalStateException("b", a);
        a.initCause(b);

        assertThat(reasons.reasonOf(a)).isEqualTo(SyncFailureReason.SOURCE_UNAVAILABLE);
    }

    @Test
    void aClientTimeoutBecomesATimeoutExceptionAndAnyOtherIoFailureDoesNot() {
        IllegalStateException response = SourceFailures.unreachable("the card source",
                new ResourceAccessException("GET http://h/x", new HttpTimeoutException("request timed out")));
        IllegalStateException connect = SourceFailures.unreachable("the card source",
                new ResourceAccessException("GET http://h/x", new HttpConnectTimeoutException("connect timed out")));
        IllegalStateException socket = SourceFailures.unreachable("the card source",
                new ResourceAccessException("GET http://h/x", new SocketTimeoutException("read timed out")));
        IllegalStateException refused = SourceFailures.unreachable("the card source",
                new ResourceAccessException("GET http://h/x", new IOException("connection refused")));

        assertThat(response).isInstanceOf(SourceTimeoutException.class)
                .hasMessage("the card source could not be read (ResourceAccessException)");
        assertThat(connect).isInstanceOf(SourceTimeoutException.class);
        assertThat(socket).isInstanceOf(SourceTimeoutException.class);
        assertThat(refused).isNotInstanceOf(SourceTimeoutException.class)
                .isNotInstanceOf(NonTransientSourceException.class)
                .hasMessageNotContaining("http://h");
    }
}
