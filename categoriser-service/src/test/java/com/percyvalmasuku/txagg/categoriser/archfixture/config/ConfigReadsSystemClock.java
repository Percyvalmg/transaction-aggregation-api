package com.percyvalmasuku.txagg.categoriser.archfixture.config;

import java.time.Clock;

/** Allowed: config is where the Clock bean is created. */
class ConfigReadsSystemClock {
    Clock clock() {
        return Clock.systemUTC();
    }
}
