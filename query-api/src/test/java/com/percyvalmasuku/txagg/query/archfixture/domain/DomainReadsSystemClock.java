package com.percyvalmasuku.txagg.query.archfixture.domain;

import java.time.Instant;

class DomainReadsSystemClock {
    Instant createdAt() {
        return Instant.now();
    }
}
