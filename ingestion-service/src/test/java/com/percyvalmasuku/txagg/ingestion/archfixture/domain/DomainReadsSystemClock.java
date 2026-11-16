package com.percyvalmasuku.txagg.ingestion.archfixture.domain;

import java.time.Instant;

class DomainReadsSystemClock {
    Instant createdAt() {
        return Instant.now();
    }
}
