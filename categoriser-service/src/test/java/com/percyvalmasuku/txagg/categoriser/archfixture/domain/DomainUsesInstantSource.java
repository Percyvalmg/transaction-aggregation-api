package com.percyvalmasuku.txagg.categoriser.archfixture.domain;

import java.time.InstantSource;

class DomainUsesInstantSource {
    InstantSource source() {
        return InstantSource.system();
    }
}
