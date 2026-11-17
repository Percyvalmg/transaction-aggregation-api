package com.percyvalmasuku.txagg.query.config;

import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the read model, bound from {@code txagg.*} (environment variable
 * {@code TXAGG_BUSINESS_ZONE}, documented in {@code .env.example}). Only the keys named here are
 * bound; the other {@code txagg.*} keys are read elsewhere.
 *
 * @param businessZone the zone in which a transaction's business date is its calendar date (AD-7);
 *     a zone id (region or offset) such as {@code Africa/Johannesburg} or {@code +02:00}, refused
 *     at start-up when unknown
 */
@ConfigurationProperties("txagg")
public record ReadModelProperties(@DefaultValue("Africa/Johannesburg") ZoneId businessZone) {

    public ReadModelProperties {
        if (businessZone == null) {
            throw new IllegalArgumentException("txagg.business-zone must be a time-zone id");
        }
    }
}
