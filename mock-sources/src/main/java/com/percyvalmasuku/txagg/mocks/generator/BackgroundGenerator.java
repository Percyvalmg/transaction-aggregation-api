package com.percyvalmasuku.txagg.mocks.generator;

import com.percyvalmasuku.txagg.mocks.admin.SourceEmitter;
import com.percyvalmasuku.txagg.mocks.config.MockProperties;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Appends one new record per demo customer to every implemented source, once per
 * {@code txagg.mock.generator.interval}, so new transactions keep arriving without any request. On
 * by default; {@code txagg.mock.generator.enabled=false} switches it off, as tests do.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty(name = "txagg.mock.generator.enabled", matchIfMissing = true)
public class BackgroundGenerator implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(BackgroundGenerator.class);

    private final List<SourceEmitter> emitters;
    private final DemoCustomers customers;
    private final Clock clock;
    private final Duration interval;

    public BackgroundGenerator(
            List<SourceEmitter> emitters, DemoCustomers customers, Clock clock, MockProperties properties) {
        this.emitters = emitters;
        this.customers = customers;
        this.clock = clock;
        this.interval = properties.generator().interval();
        if (interval == null || interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("txagg.mock.generator.interval must be positive");
        }
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(new FixedDelayTask(this::round, interval, interval));
    }

    /** One round: one new record per demo customer and implemented source, timed now. */
    void round() {
        for (SourceEmitter emitter : emitters) {
            for (UUID customerId : customers.ids()) {
                List<String> ids = emitter.emit(customerId, 1, clock.instant());
                log.debug("Generated source={} customerId={} transactionIds={}",
                        emitter.source(), customerId, ids);
            }
        }
    }
}
