package com.percyvalmasuku.txagg.mocks.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the mock, bound from {@code txagg.mock.*} (environment variables
 * {@code TXAGG_MOCK_*}, documented in {@code .env.example}).
 *
 * @param seed seed of every generated record: the same seed gives the same records
 * @param generator the background generator that appends records without any request
 */
@ConfigurationProperties("txagg.mock")
public record MockProperties(long seed, Generator generator) {

    /**
     * @param enabled whether the generator runs; tests switch it off
     * @param interval time between two rounds; each round appends one record per demo customer
     */
    public record Generator(boolean enabled, Duration interval) {}
}
