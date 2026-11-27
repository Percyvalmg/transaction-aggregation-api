package com.percyvalmasuku.txagg.categoriser;

import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Every span the service ends, kept in memory as it ends: a span processor Spring Boot adds to the
 * service's tracer provider beside the OTLP export. It keeps its spans when the provider shuts
 * down, so a test reads them whatever context closed before.
 */
@Configuration(proxyBeanMethods = false)
public class CapturedSpans {

    private static final Queue<SpanData> ENDED = new ConcurrentLinkedQueue<>();

    @Bean
    SpanProcessor inMemorySpanProcessor() {
        return new SpanProcessor() {
            @Override
            public void onStart(Context parentContext, ReadWriteSpan span) {
                // Only ended spans are kept.
            }

            @Override
            public boolean isStartRequired() {
                return false;
            }

            @Override
            public void onEnd(ReadableSpan span) {
                ENDED.add(span.toSpanData());
            }

            @Override
            public boolean isEndRequired() {
                return true;
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
    }

    /** The spans ended so far of {@code traceId}. */
    public static List<SpanData> ofTrace(String traceId) {
        return ENDED.stream().filter(span -> span.getTraceId().equals(traceId)).toList();
    }
}
