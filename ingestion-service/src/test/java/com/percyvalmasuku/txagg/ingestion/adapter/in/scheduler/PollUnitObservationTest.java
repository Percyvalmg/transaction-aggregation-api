package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.UnitOutcome;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Each unit's span is the root of a trace of its own, whatever is current on the polling thread. */
class PollUnitObservationTest {

    private static final UUID CUSTOMER = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");

    private final InMemorySpanExporter exported = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider =
            SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exported)).build();
    private final ObservationRegistry observations = ObservationRegistry.create();
    private final PollUnitObservation units = new PollUnitObservation(observations);

    @BeforeEach
    void traceObservations() {
        observations.observationConfig().observationHandler(new DefaultTracingObservationHandler(
                new OtelTracer(tracerProvider.get("test"), new OtelCurrentTraceContext(), event -> {})));
    }

    @AfterEach
    void close() {
        tracerProvider.close();
    }

    private SpanData unitSpan() {
        return exported.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("ingest CARD"))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void theUnitIsARootUnderACurrentObservation() {
        // As Spring's @Scheduled observation would be on a scheduler thread.
        Observation scheduled = Observation.start("tasks.scheduled.execution", observations);
        try (var _ = scheduled.openScope()) {
            units.observe(Source.CARD, CUSTOMER, () -> new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 0, 0, 0, 1));
        } finally {
            scheduled.stop();
        }

        SpanData unit = unitSpan();
        SpanData round = exported.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("tasks.scheduled.execution"))
                .findFirst()
                .orElseThrow();
        assertThat(unit.getParentSpanId()).isEqualTo(SpanId.getInvalid());
        assertThat(unit.getTraceId()).isNotEqualTo(round.getTraceId());
    }

    @Test
    void theUnitIsARootUnderACurrentSpan() {
        Span current = tracerProvider.get("test").spanBuilder("current").startSpan();
        try (var _ = current.makeCurrent()) {
            units.observe(Source.CARD, CUSTOMER, () -> new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 0, 0, 0, 1));
        } finally {
            current.end();
        }

        SpanData unit = unitSpan();
        assertThat(unit.getParentSpanId()).isEqualTo(SpanId.getInvalid());
        assertThat(unit.getTraceId()).isNotEqualTo(current.getSpanContext().getTraceId());
    }

    @Test
    void aUnitThatReturnsAFailureEndsItsSpanInError() {
        IllegalStateException failure = new IllegalStateException("the card source is down");
        UnitOutcome outcome = units.observe(Source.CARD, CUSTOMER,
                () -> new UnitOutcome(UnitOutcome.Status.FAILED, 0, 0, 0, 0, 0, failure));

        assertThat(outcome.failureCause()).contains(failure);
        SpanData unit = unitSpan();
        assertThat(unit.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(unit.getEvents()).extracting(EventData::getName).contains("exception");
    }

    @Test
    void aUnitThatSucceedsEndsItsSpanWithoutAnError() {
        units.observe(Source.CARD, CUSTOMER, () -> new UnitOutcome(UnitOutcome.Status.SUCCEEDED, 0, 0, 0, 1));

        assertThat(unitSpan().getStatus().getStatusCode()).isNotEqualTo(StatusCode.ERROR);
        assertThat(unitSpan().getEvents()).isEmpty();
    }
}
