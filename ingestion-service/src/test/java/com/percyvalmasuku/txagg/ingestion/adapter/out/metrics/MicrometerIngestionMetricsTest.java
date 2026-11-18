package com.percyvalmasuku.txagg.ingestion.adapter.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.adapter.out.source.NonTransientSourceException;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MicrometerIngestionMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerIngestionMetrics metrics = new MicrometerIngestionMetrics(registry);

    @Test
    void everyCounterExistsAtZeroForEverySourceAndOutcome() {
        for (Source source : Source.values()) {
            for (String outcome : Set.of("success", "failure", "rejected")) {
                assertThat(units(source, outcome)).as(source + " " + outcome).isZero();
            }
            assertThat(ingested(source)).isZero();
            assertThat(rejectedRecords(source)).isZero();
        }
    }

    @Test
    void aSuccessfulUnitOfTwoPagesCountsItsRecordsAndOneSuccess() {
        metrics.pageCommitted(Source.CARD, 2, 1);
        metrics.pageCommitted(Source.CARD, 3, 0);
        metrics.unitSucceeded(Source.CARD);

        assertThat(units(Source.CARD, "success")).isEqualTo(1);
        assertThat(ingested(Source.CARD)).isEqualTo(5);
        assertThat(rejectedRecords(Source.CARD)).isEqualTo(1);
        assertThat(units(Source.EFT, "success")).as("other sources untouched").isZero();
    }

    @Test
    void aBreakerOrBulkheadRefusalIsRejectedAndAnythingElseAFailure() {
        metrics.unitFailed(Source.POS, CallNotPermittedException.createCallNotPermittedException(
                CircuitBreaker.ofDefaults("pos")));
        metrics.unitFailed(Source.POS, BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("pos")));
        metrics.unitFailed(Source.POS, new IllegalStateException("wrapped",
                CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("pos"))));
        metrics.unitFailed(Source.POS, new UncheckedIOException(new IOException("timeout")));
        metrics.unitFailed(Source.POS, new NonTransientSourceException("400"));
        metrics.unitFailed(Source.POS, new IllegalStateException("store is down"));

        assertThat(units(Source.POS, "rejected")).isEqualTo(3);
        assertThat(units(Source.POS, "failure")).isEqualTo(3);
        assertThat(units(Source.POS, "success")).isZero();
    }

    @Test
    void noMeterCarriesATagOtherThanSourceAndOutcome() {
        metrics.pageCommitted(Source.EFT, 1, 1);
        metrics.unitSucceeded(Source.EFT);

        Set<String> keys = registry.getMeters().stream()
                .map(Meter::getId)
                .flatMap(id -> id.getTags().stream())
                .map(Tag::getKey)
                .collect(Collectors.toSet());
        assertThat(keys).containsExactlyInAnyOrder("source", "outcome");
        assertThat(registry.getMeters()).extracting(meter -> meter.getId().getName()).containsOnly(
                "txagg.ingestion.units", "txagg.ingestion.records.ingested", "txagg.ingestion.records.rejected");
        assertThat(registry.find("txagg.ingestion.records.ingested").meters())
                .allSatisfy(meter -> assertThat(meter.getId().getTags()).extracting(Tag::getKey).containsExactly("source"));
        assertThat(registry.find("txagg.ingestion.units").meters()).hasSize(Source.values().length * 3);
    }

    private double units(Source source, String outcome) {
        return registry.get("txagg.ingestion.units").tag("source", source.name()).tag("outcome", outcome)
                .counter().count();
    }

    private double ingested(Source source) {
        return registry.get("txagg.ingestion.records.ingested").tag("source", source.name()).counter().count();
    }

    private double rejectedRecords(Source source) {
        return registry.get("txagg.ingestion.records.rejected").tag("source", source.name()).counter().count();
    }
}
