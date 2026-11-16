package com.percyvalmasuku.txagg.ingestion.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of ingestion, bound from {@code txagg.ingestion.*} (environment variables
 * {@code TXAGG_INGESTION_*}, documented in {@code .env.example}).
 *
 * @param cursorLease how long a unit of work holds a cursor; a unit that dies holding it blocks the
 *     cursor for at most this long
 */
@ConfigurationProperties("txagg.ingestion")
public record IngestionProperties(Duration cursorLease) {

    public IngestionProperties {
        if (cursorLease == null || cursorLease.isNegative() || cursorLease.isZero()) {
            throw new IllegalArgumentException("txagg.ingestion.cursor-lease must be a positive duration");
        }
    }
}
