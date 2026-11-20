package com.percyvalmasuku.txagg.ingestion.application;

import java.time.Duration;
import java.util.Objects;

/**
 * A sync was requested inside the cooldown after the customer's last sync ended {@code COMPLETE}
 * or {@code PARTIAL}; nothing was created.
 */
public class SyncCoolingDownException extends RuntimeException {

    private final Duration remaining;

    /** @param remaining how long the cooldown still runs; positive */
    public SyncCoolingDownException(Duration remaining) {
        Objects.requireNonNull(remaining, "remaining");
        if (remaining.isNegative() || remaining.isZero()) {
            throw new IllegalArgumentException("the cooldown still runs");
        }
        super("a sync was requested inside the cooldown");
        this.remaining = remaining;
    }

    /** How long the cooldown still runs. */
    public Duration remaining() {
        return remaining;
    }

    /** The time to wait in whole seconds, rounded up, as {@code Retry-After} carries it: at least 1. */
    public long retryAfterSeconds() {
        return remaining.getSeconds() + (remaining.getNano() > 0 ? 1 : 0);
    }
}
