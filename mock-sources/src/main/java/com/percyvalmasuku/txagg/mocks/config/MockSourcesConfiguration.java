package com.percyvalmasuku.txagg.mocks.config;

import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The clock every component reads time from, and the mock's settings. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MockProperties.class)
public class MockSourcesConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
