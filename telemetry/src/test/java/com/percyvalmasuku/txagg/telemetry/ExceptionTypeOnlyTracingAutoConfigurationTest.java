package com.percyvalmasuku.txagg.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.SpanExporters;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** A service that depends on this module exports its spans through the type-only wrapper only. */
class ExceptionTypeOnlyTracingAutoConfigurationTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    OpenTelemetryTracingAutoConfiguration.class, ExceptionTypeOnlyTracingAutoConfiguration.class))
            .withBean(Resource.class, Resource::empty)
            .withBean(OpenTelemetry.class, OpenTelemetry::noop)
            .withBean("exporter", SpanExporter.class, InMemorySpanExporter::create);

    @Test
    void everyExporterOfTheContextIsWrappedAndBootsOwnListBacksOff() {
        context.run(started -> {
            assertThat(started).hasSingleBean(SpanExporters.class);
            assertThat(started.getBean(SpanExporters.class).list())
                    .singleElement()
                    .isInstanceOf(ExceptionTypeOnlySpanExporter.class);
        });
    }
}
