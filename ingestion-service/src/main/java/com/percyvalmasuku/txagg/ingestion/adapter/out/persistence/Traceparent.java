package com.percyvalmasuku.txagg.ingestion.adapter.out.persistence;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;

/**
 * The W3C {@code traceparent} of the current span (AD-14), stored on each outbox row so the relay
 * can send it as a record header: {@code 00-<trace id>-<span id>-<flags>}.
 */
final class Traceparent {

    private Traceparent() {}

    /** The current span's {@code traceparent}; null when no valid span is active. */
    static String current() {
        return of(Span.current().getSpanContext());
    }

    static String of(SpanContext context) {
        if (context == null || !context.isValid()) {
            return null;
        }
        return "00-" + context.getTraceId() + "-" + context.getSpanId() + "-" + context.getTraceFlags().asHex();
    }
}
