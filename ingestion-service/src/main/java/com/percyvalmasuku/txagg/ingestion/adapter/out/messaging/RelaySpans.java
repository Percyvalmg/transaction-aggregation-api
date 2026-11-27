package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import org.apache.kafka.common.header.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The relay's publish span of one outbox row (AD-14), the link between the ingest trace and the
 * consumers. The relay runs on its own schedule, outside the span that stored the row; so its span
 * is started as a child of the W3C {@code traceparent} stored on the row, and the record's
 * {@code traceparent} header is that span's context. The consumers then continue the stored trace,
 * with the relay's span between the store and the consume.
 *
 * <p>A row stored without a valid {@code traceparent} is published in a trace of its own, and that
 * is logged with its {@code eventId}. The span carries only {@code eventId}, {@code transactionId}
 * and the messaging system and destination: never a field of the transaction.
 */
final class RelaySpans {

    static final String TRACEPARENT_HEADER = "traceparent";

    private static final Logger log = LoggerFactory.getLogger(RelaySpans.class);
    private static final W3CTraceContextPropagator W3C = W3CTraceContextPropagator.getInstance();

    private static final TextMapGetter<Map<String, String>> FROM_MAP = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private static final TextMapSetter<Headers> TO_HEADERS = (headers, key, value) -> {
        if (headers != null) {
            headers.remove(key);
            headers.add(key, value.getBytes(StandardCharsets.US_ASCII));
        }
    };

    private final Tracer tracer;
    private final String destination;

    RelaySpans(Tracer tracer, String destination) {
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.destination = Objects.requireNonNull(destination, "destination");
    }

    /** Starts the publish span of {@code row}: a child of its stored trace context when it has one. */
    Span start(OutboxRow row) {
        SpanBuilder span = tracer.spanBuilder(destination + " publish")
                .setSpanKind(SpanKind.PRODUCER)
                .setAttribute(AttributeKey.stringKey("messaging.system"), "kafka")
                .setAttribute(AttributeKey.stringKey("messaging.operation"), "publish")
                .setAttribute(AttributeKey.stringKey("messaging.destination.name"), destination)
                .setAttribute(AttributeKey.stringKey("eventId"), row.eventId().toString())
                .setAttribute(AttributeKey.stringKey("transactionId"), row.transactionId().toString());
        Context stored = storedContext(row.traceparent());
        if (Span.fromContext(stored).getSpanContext().isValid()) {
            span.setParent(stored);
        } else {
            span.setNoParent();
            log.atInfo()
                    .addKeyValue("eventId", row.eventId())
                    .log("Outbox row has no stored trace context; it is published in a trace of its own");
        }
        return span.startSpan();
    }

    /** Sets the record's {@code traceparent} header to {@code span}'s context, replacing any other. */
    static void inject(Span span, Headers headers) {
        W3C.inject(Context.root().with(span), headers, TO_HEADERS);
    }

    /** Ends {@code span} once the record is acknowledged, or with an error status when it is not. */
    static void end(Span span, Throwable failure) {
        if (failure != null) {
            // The type only: an exception message may carry event data (NFR5).
            span.setStatus(StatusCode.ERROR, failure.getClass().getSimpleName());
        }
        span.end();
    }

    private static Context storedContext(String traceparent) {
        if (traceparent == null || traceparent.isBlank()) {
            return Context.root();
        }
        return W3C.extract(Context.root(), Map.of(TRACEPARENT_HEADER, traceparent), FROM_MAP);
    }
}
