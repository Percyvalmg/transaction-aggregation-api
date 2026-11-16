package com.percyvalmasuku.txagg.ingestion.archfixture.domain;

import java.time.InstantSource;

class DomainUsesInstantSource {
    InstantSource source() {
        return InstantSource.system();
    }
}
