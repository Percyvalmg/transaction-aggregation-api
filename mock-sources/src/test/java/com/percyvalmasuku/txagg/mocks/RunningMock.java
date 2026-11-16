package com.percyvalmasuku.txagg.mocks;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The mock on a random port, with OTLP export and the background generator off. Every test uses it
 * except the one that tests the generator.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "management.otlp.metrics.export.enabled=false",
            "management.tracing.export.otlp.enabled=false",
            "txagg.mock.generator.enabled=false"
        })
public @interface RunningMock {}
