package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** The relay's publish span: a child of the trace stored on the row, and the record header's context. */
class RelaySpansTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String STORE_SPAN_ID = "b7ad6b7169203331";
    private static final String STORED = "00-" + TRACE_ID + "-" + STORE_SPAN_ID + "-01";
    private static final UUID EVENT = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
    private static final UUID TRANSACTION = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");
    private static final String DESCRIPTION = "Synthetic purchase at Bo-Kaap Bistro";
    private static final String CARD_REF = "XXXX-XXXX-XXXX-4242";

    private final InMemorySpanExporter exported = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider =
            SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exported)).build();
    private final RelaySpans spans = new RelaySpans(tracerProvider.get("test"), "txagg.transaction.ingested.v1");

    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        logged.start();
        ((Logger) LoggerFactory.getLogger(RelaySpans.class)).addAppender(logged);
    }

    @AfterEach
    void close() {
        ((Logger) LoggerFactory.getLogger(RelaySpans.class)).detachAppender(logged);
        tracerProvider.close();
    }

    private static OutboxRow row(String traceparent) {
        return new OutboxRow(7L, EVENT, Instant.parse("2026-11-16T10:00:00Z"), traceparent, TRANSACTION,
                UUID.randomUUID(), "CARD", "C-1", new BigDecimal("10.00"), "ZAR", "DEBIT",
                Instant.parse("2026-11-15T10:00:00Z"), DESCRIPTION, "5812", CARD_REF);
    }

    private static String header(RecordHeaders headers) {
        Header header = headers.lastHeader(RelaySpans.TRACEPARENT_HEADER);
        return header == null ? null : new String(header.value(), StandardCharsets.US_ASCII);
    }

    @Test
    void theHeaderCarriesTheStoredTraceIdWithTheRelaySpanAsItsParent() {
        Span span = spans.start(row(STORED));
        RecordHeaders headers = new RecordHeaders();
        RelaySpans.inject(span, headers);
        RelaySpans.end(span, null);

        SpanData relay = exported.getFinishedSpanItems().getFirst();
        assertThat(relay.getTraceId()).as("the relay span joins the stored trace").isEqualTo(TRACE_ID);
        assertThat(relay.getParentSpanId()).as("the relay span is a child of the store span").isEqualTo(STORE_SPAN_ID);
        assertThat(relay.getKind()).isEqualTo(SpanKind.PRODUCER);
        assertThat(header(headers)).as("the header names the relay span, in the stored trace")
                .isEqualTo("00-" + TRACE_ID + "-" + relay.getSpanId() + "-01");
        assertThat(headers.toArray()).as("one traceparent header, no other").hasSize(1);
    }

    @Test
    void theSpanCarriesTheEventAndTransactionIdsAndNoFieldOfTheTransaction() {
        RelaySpans.end(spans.start(row(STORED)), null);

        SpanData relay = exported.getFinishedSpanItems().getFirst();
        assertThat(relay.getAttributes().get(AttributeKey.stringKey("eventId"))).isEqualTo(EVENT.toString());
        assertThat(relay.getAttributes().get(AttributeKey.stringKey("transactionId"))).isEqualTo(TRANSACTION.toString());
        assertThat(relay.getAttributes().get(AttributeKey.stringKey("messaging.destination.name")))
                .isEqualTo("txagg.transaction.ingested.v1");
        assertThat(relay.getAttributes().asMap().values()).extracting(String::valueOf)
                .noneMatch(value -> value.contains(DESCRIPTION) || value.contains(CARD_REF));
    }

    @Test
    void aRowWithoutAStoredTraceIsPublishedInATraceOfItsOwnAndLoggedByItsEventId() {
        Span span = spans.start(row(null));
        RecordHeaders headers = new RecordHeaders();
        RelaySpans.inject(span, headers);
        RelaySpans.end(span, null);

        SpanData relay = exported.getFinishedSpanItems().getFirst();
        assertThat(relay.getParentSpanContext().isValid()).as("a root span").isFalse();
        assertThat(header(headers)).startsWith("00-" + relay.getTraceId() + "-" + relay.getSpanId() + "-");
        assertThat(logged.list).singleElement().satisfies(line -> {
            assertThat(line.getFormattedMessage()).contains("no stored trace context");
            assertThat(line.getKeyValuePairs()).extracting(pair -> pair.key + "=" + pair.value)
                    .containsExactly("eventId=" + EVENT);
        });
    }

    @Test
    void anUnreadableStoredTraceIsTreatedAsNone() {
        RelaySpans.end(spans.start(row("not-a-traceparent")), null);

        assertThat(exported.getFinishedSpanItems().getFirst().getParentSpanContext().isValid()).isFalse();
    }

    @Test
    void aFailedSendEndsTheSpanWithAnErrorNamingTheFailureTypeOnly() {
        RelaySpans.end(spans.start(row(STORED)), new TimeoutException("record of " + DESCRIPTION));

        SpanData relay = exported.getFinishedSpanItems().getFirst();
        assertThat(relay.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(relay.getStatus().getDescription()).isEqualTo("TimeoutException");
    }
}
