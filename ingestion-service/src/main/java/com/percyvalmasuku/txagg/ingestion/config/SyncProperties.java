package com.percyvalmasuku.txagg.ingestion.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of on-demand sync, bound from {@code txagg.sync.*} (environment variables
 * {@code TXAGG_SYNC_*}, documented in {@code .env.example}).
 *
 * @param sourceWait longest wait for the cursor of a source another unit holds; past it the source
 *     fails with {@code TIMEOUT}
 * @param claimRetryInterval time between two attempts to claim a cursor another unit holds
 * @param completionCheckInterval time between the end of one check for syncs that can end and the
 *     start of the next
 */
@ConfigurationProperties("txagg.sync")
public record SyncProperties(Duration sourceWait, Duration claimRetryInterval, Duration completionCheckInterval) {

    public SyncProperties {
        requirePositive(sourceWait, "txagg.sync.source-wait");
        requirePositive(claimRetryInterval, "txagg.sync.claim-retry-interval");
        requirePositive(completionCheckInterval, "txagg.sync.completion-check-interval");
    }

    private static void requirePositive(Duration duration, String property) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(property + " must be a positive duration");
        }
    }
}
