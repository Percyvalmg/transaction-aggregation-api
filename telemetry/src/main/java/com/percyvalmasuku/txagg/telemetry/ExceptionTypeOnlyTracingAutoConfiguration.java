package com.percyvalmasuku.txagg.telemetry;

import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.SpanExporters;
import org.springframework.context.annotation.Bean;

/**
 * Every span exporter of the context, the OTLP one included, behind an
 * {@link ExceptionTypeOnlySpanExporter}: an exception's message never leaves a service in a span
 * (AD-14). Runs before Spring Boot's tracing auto-configuration, whose own {@link SpanExporters}
 * (the same exporters as they are) then backs off.
 */
@AutoConfiguration(before = OpenTelemetryTracingAutoConfiguration.class)
@ConditionalOnClass(SpanExporters.class)
public class ExceptionTypeOnlyTracingAutoConfiguration {

    @Bean
    SpanExporters spanExporters(ObjectProvider<SpanExporter> exporters) {
        return SpanExporters.of(exporters.orderedStream().map(ExceptionTypeOnlySpanExporter::new).toList());
    }
}
