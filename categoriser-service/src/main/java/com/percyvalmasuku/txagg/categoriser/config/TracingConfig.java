package com.percyvalmasuku.txagg.categoriser.config;

import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.SpanExporters;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Every span exporter of the context, the OTLP one included, behind an
 * {@link ExceptionTypeOnlySpanExporter}: an exception's message never leaves the service in a span
 * (AD-14). Replaces Spring Boot's own {@link SpanExporters}, which lists the same exporters as they are.
 */
@Configuration(proxyBeanMethods = false)
public class TracingConfig {

    @Bean
    SpanExporters spanExporters(ObjectProvider<SpanExporter> exporters) {
        return SpanExporters.of(exporters.orderedStream().map(ExceptionTypeOnlySpanExporter::new).toList());
    }
}
