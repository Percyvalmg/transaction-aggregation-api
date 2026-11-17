package com.percyvalmasuku.txagg.ingestion.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the outbox relay, bound from {@code txagg.outbox.*} (environment variables
 * {@code TXAGG_OUTBOX_*}, documented in {@code .env.example}).
 *
 * @param relayInterval time between the end of one batch and the start of the next
 * @param batchSize most outbox rows one batch publishes
 * @param sendTimeout longest wait for the acknowledgements of one batch; a paused broker fails the
 *     batch within it instead of blocking the relay
 * @param maxAttempts failures specific to one row (the broker refuses its record, or it cannot be
 *     built into an event) after which the row is parked and no longer published
 * @param relay the trigger of batches
 */
@ConfigurationProperties("txagg.outbox")
public record OutboxProperties(
        Duration relayInterval,
        int batchSize,
        Duration sendTimeout,
        @DefaultValue("5") int maxAttempts,
        @DefaultValue Relay relay) {

    public OutboxProperties {
        requirePositive(relayInterval, "txagg.outbox.relay-interval");
        requirePositive(sendTimeout, "txagg.outbox.send-timeout");
        if (batchSize < 1) {
            throw new IllegalArgumentException("txagg.outbox.batch-size must be a positive integer");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("txagg.outbox.max-attempts must be a positive integer");
        }
    }

    /** @param enabled whether batches run on their own; tests switch it off */
    public record Relay(@DefaultValue("true") boolean enabled) {}

    private static void requirePositive(Duration duration, String property) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(property + " must be a positive duration");
        }
    }
}
