package com.percyvalmasuku.txagg.ingestion.adapter.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.fakes.MutableClock;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MicrometerOutboxMetricsTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MutableClock clock = new MutableClock(NOW);
    private final AtomicReference<MicrometerOutboxMetrics.Backlog> backlog =
            new AtomicReference<>(new MicrometerOutboxMetrics.Backlog(0, 0, null));
    private final AtomicInteger reads = new AtomicInteger();
    private final MicrometerOutboxMetrics metrics = new MicrometerOutboxMetrics(registry, () -> {
        reads.incrementAndGet();
        MicrometerOutboxMetrics.Backlog current = backlog.get();
        if (current == null) {
            throw new IllegalStateException("database out of reach");
        }
        return current;
    }, clock);

    private double gauge(String name) {
        return registry.get(name).gauge().value();
    }

    private double publishes(String outcome) {
        return registry.get(MicrometerOutboxMetrics.PUBLISHES).tag("outcome", outcome).counter().count();
    }

    @Test
    void everyMeterExistsAtZeroWithAnOutcomeTagOnly() {
        assertThat(gauge(MicrometerOutboxMetrics.PENDING)).isZero();
        assertThat(gauge(MicrometerOutboxMetrics.PARKED)).isZero();
        assertThat(gauge(MicrometerOutboxMetrics.OLDEST_PENDING_AGE)).isZero();
        assertThat(publishes("published")).isZero();
        assertThat(publishes("failed")).isZero();
        Set<String> tagKeys = registry.getMeters().stream()
                .map(Meter::getId)
                .flatMap(id -> id.getTags().stream())
                .map(Tag::getKey)
                .collect(Collectors.toSet());
        assertThat(tagKeys).containsExactly("outcome");
    }

    @Test
    void theGaugesShowThePendingAndParkedRowsAndTheOldestPendingRowsAge() {
        backlog.set(new MicrometerOutboxMetrics.Backlog(12, 1, NOW.minus(Duration.ofSeconds(90))));
        clock.advance(MicrometerOutboxMetrics.SNAPSHOT_TTL);

        assertThat(gauge(MicrometerOutboxMetrics.PENDING)).isEqualTo(12);
        assertThat(gauge(MicrometerOutboxMetrics.PARKED)).isEqualTo(1);
        assertThat(gauge(MicrometerOutboxMetrics.OLDEST_PENDING_AGE)).isEqualTo(91);
    }

    @Test
    void theGaugesShareOneSnapshotUntilItExpires() {
        clock.advance(MicrometerOutboxMetrics.SNAPSHOT_TTL);
        gauge(MicrometerOutboxMetrics.PENDING);
        int before = reads.get();

        gauge(MicrometerOutboxMetrics.PARKED);
        gauge(MicrometerOutboxMetrics.OLDEST_PENDING_AGE);
        assertThat(reads.get()).isEqualTo(before);

        clock.advance(MicrometerOutboxMetrics.SNAPSHOT_TTL);
        gauge(MicrometerOutboxMetrics.PENDING);
        assertThat(reads.get()).isEqualTo(before + 1);
    }

    @Test
    void aClockSteppingBackTakesANewSnapshot() {
        clock.advance(Duration.ofMinutes(1));
        gauge(MicrometerOutboxMetrics.PENDING);
        int before = reads.get();
        backlog.set(new MicrometerOutboxMetrics.Backlog(4, 0, null));

        clock.advance(Duration.ofSeconds(-30));

        assertThat(gauge(MicrometerOutboxMetrics.PENDING)).isEqualTo(4);
        assertThat(reads.get()).isEqualTo(before + 1);
    }

    @Test
    void anUnreadableOutboxShowsNoValue() {
        backlog.set(null);
        clock.advance(MicrometerOutboxMetrics.SNAPSHOT_TTL);

        assertThat(gauge(MicrometerOutboxMetrics.PENDING)).isNaN();
        assertThat(gauge(MicrometerOutboxMetrics.OLDEST_PENDING_AGE)).isNaN();
    }

    @Test
    void theRelaysRowsAreCountedByOutcome() {
        metrics.published(3);
        metrics.published(0);
        metrics.failed(2);

        assertThat(publishes("published")).isEqualTo(3);
        assertThat(publishes("failed")).isEqualTo(2);
    }
}
