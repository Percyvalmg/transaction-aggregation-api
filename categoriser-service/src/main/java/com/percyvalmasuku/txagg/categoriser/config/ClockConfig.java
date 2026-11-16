package com.percyvalmasuku.txagg.categoriser.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The single source of time. Code outside {@code config} takes this {@link Clock} and never reads
 * the system clock itself; the architecture test enforces that.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
