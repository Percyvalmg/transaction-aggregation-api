package com.percyvalmasuku.txagg.categoriser.archfixture.adapter.in;

import java.time.Clock;

class InboundUsesSystemClock {
    Clock clock() {
        return Clock.systemUTC();
    }
}
