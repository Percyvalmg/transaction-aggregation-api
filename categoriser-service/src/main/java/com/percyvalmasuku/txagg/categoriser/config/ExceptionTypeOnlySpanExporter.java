package com.percyvalmasuku.txagg.categoriser.config;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * A span exporter that lets only an exception's type leave the service (AD-14, NFR5). An
 * observation that ends in error records its exception on the span when the error happens: the
 * {@code exception} event's message and stack trace (whose lines repeat the messages of the
 * exception and its causes), and a status description that is the message. A message may hold a
 * record's data: an HTTP response body, an SQL statement's values, a deserialiser's input. So each
 * {@code exception} event keeps its {@code exception.type} only, and an error status whose span
 * recorded an exception is described by that type's simple name, as the relay's spans already are.
 * Spans without an exception pass unchanged.
 */
public final class ExceptionTypeOnlySpanExporter implements SpanExporter {

    static final String EXCEPTION_EVENT = "exception";
    static final AttributeKey<String> EXCEPTION_TYPE = AttributeKey.stringKey("exception.type");

    private final SpanExporter delegate;

    public ExceptionTypeOnlySpanExporter(SpanExporter delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        return delegate.export(spans.stream().map(ExceptionTypeOnlySpanExporter::typeOnly).toList());
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    /** {@code span} with each exception reduced to its type; {@code span} itself when it has none. */
    static SpanData typeOnly(SpanData span) {
        List<EventData> events = new ArrayList<>(span.getEvents().size());
        String lastType = null;
        boolean exception = false;
        for (EventData event : span.getEvents()) {
            if (EXCEPTION_EVENT.equals(event.getName())) {
                exception = true;
                String type = event.getAttributes().get(EXCEPTION_TYPE);
                lastType = type == null ? lastType : type;
                Attributes attributes = type == null ? Attributes.empty() : Attributes.of(EXCEPTION_TYPE, type);
                events.add(EventData.create(event.getEpochNanos(), EXCEPTION_EVENT, attributes));
            } else {
                events.add(event);
            }
        }
        if (!exception) {
            return span;
        }
        StatusData status = status(span.getStatus(), lastType);
        return new DelegatingSpanData(span) {
            @Override
            public List<EventData> getEvents() {
                return events;
            }

            @Override
            public StatusData getStatus() {
                return status;
            }
        };
    }

    private static StatusData status(StatusData status, String type) {
        if (status.getStatusCode() != StatusCode.ERROR || status.getDescription().isEmpty()) {
            return status;
        }
        return type == null ? StatusData.error() : StatusData.create(StatusCode.ERROR, simpleName(type));
    }

    private static String simpleName(String type) {
        int dot = type.lastIndexOf('.');
        return dot < 0 ? type : type.substring(dot + 1);
    }
}
