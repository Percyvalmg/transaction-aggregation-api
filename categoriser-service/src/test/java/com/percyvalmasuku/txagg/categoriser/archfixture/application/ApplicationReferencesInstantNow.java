package com.percyvalmasuku.txagg.categoriser.archfixture.application;

import java.time.Instant;
import java.util.function.Supplier;

class ApplicationReferencesInstantNow {
    Supplier<Instant> now = Instant::now;
}
