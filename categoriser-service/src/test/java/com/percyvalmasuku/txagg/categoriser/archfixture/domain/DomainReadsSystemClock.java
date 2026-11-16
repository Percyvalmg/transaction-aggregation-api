package com.percyvalmasuku.txagg.categoriser.archfixture.domain;

import java.time.Instant;

class DomainReadsSystemClock {
    Instant createdAt() {
        return Instant.now();
    }
}
