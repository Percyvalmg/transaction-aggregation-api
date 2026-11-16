package com.percyvalmasuku.txagg.categoriser.archfixture.domain;

import java.time.Clock;
import java.time.Instant;

/** Allowed: the time comes from a Clock. */
class DomainUsesInjectedClock {
    Instant createdAt(Clock clock) {
        return Instant.now(clock);
    }
}
