package com.percyvalmasuku.txagg.query.archfixture.domain;

import java.time.InstantSource;

class DomainUsesInstantSource {
    InstantSource source() {
        return InstantSource.system();
    }
}
