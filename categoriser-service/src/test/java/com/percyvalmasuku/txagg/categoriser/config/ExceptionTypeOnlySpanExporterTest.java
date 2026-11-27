package com.percyvalmasuku.txagg.categoriser.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** An observation that ends in error exports its exception's type, never its message (AD-14). */
class ExceptionTypeOnlySpanExporterTest {

    private static final String RECORD_DATA = "Synthetic purchase at Bo-Kaap Bistro, card XXXX-XXXX-XXXX-4242";

    private final InMemorySpanExporter exported = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(new ExceptionTypeOnlySpanExporter(exported)))
            .build();
    private final ObservationRegistry observations = ObservationRegistry.create();

    @BeforeEach
    void traceObservations() {
        observations.observationConfig().observationHandler(new DefaultTracingObservationHandler(
                new OtelTracer(tracerProvider.get("test"), new OtelCurrentTraceContext(), event -> {})));
    }

    @AfterEach
    void close() {
        tracerProvider.close();
    }

    @Test
    void anObservationEndingInErrorExportsTheExceptionsTypeOnly() {
        Observation observation = Observation.createNotStarted("txagg.test", observations);

        assertThatThrownBy(() -> observation.observe(() -> {
            throw new IllegalStateException(RECORD_DATA, new IllegalArgumentException(RECORD_DATA));
        })).isInstanceOf(IllegalStateException.class);

        SpanData span = exported.getFinishedSpanItems().getFirst();
        assertThat(span.getEvents()).singleElement().satisfies(event -> {
            assertThat(event.getName()).isEqualTo("exception");
            assertThat(event.getAttributes().asMap())
                    .containsOnlyKeys(ExceptionTypeOnlySpanExporter.EXCEPTION_TYPE)
                    .containsValue("java.lang.IllegalStateException");
        });
        assertThat(span.getStatus()).isEqualTo(StatusData.create(StatusCode.ERROR, "IllegalStateException"));
        assertThat(span.toString()).doesNotContain("Bo-Kaap").doesNotContain("4242");
    }

    @Test
    void aSpanWithoutAnExceptionIsExportedAsItIs() {
        Span span = tracerProvider.get("test").spanBuilder("publish").startSpan();
        span.addEvent("acknowledged");
        span.setStatus(StatusCode.ERROR, "TimeoutException");
        span.end();

        SpanData exportedSpan = exported.getFinishedSpanItems().getFirst();
        assertThat(exportedSpan.getEvents()).extracting(EventData::getName).containsExactly("acknowledged");
        assertThat(exportedSpan.getStatus()).isEqualTo(StatusData.create(StatusCode.ERROR, "TimeoutException"));
    }
}
