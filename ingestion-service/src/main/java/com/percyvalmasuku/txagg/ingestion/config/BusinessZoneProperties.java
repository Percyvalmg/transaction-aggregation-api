package com.percyvalmasuku.txagg.ingestion.config;

import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The zone the API shows times at, bound from {@code txagg.business-zone} (environment variable
 * {@code TXAGG_BUSINESS_ZONE}), as on {@code query-api}. Only this key is bound; the other
 * {@code txagg.*} keys are read elsewhere.
 *
 * @param businessZone a zone id (region or offset) such as {@code Africa/Johannesburg} or
 *     {@code +02:00}, refused at start-up when unknown
 */
@ConfigurationProperties("txagg")
public record BusinessZoneProperties(@DefaultValue("Africa/Johannesburg") ZoneId businessZone) {

    public BusinessZoneProperties {
        if (businessZone == null) {
            throw new IllegalArgumentException("txagg.business-zone must be a time-zone id");
        }
    }
}
