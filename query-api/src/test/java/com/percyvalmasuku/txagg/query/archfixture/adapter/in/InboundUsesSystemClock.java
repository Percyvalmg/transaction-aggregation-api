package com.percyvalmasuku.txagg.query.archfixture.adapter.in;

import java.time.Clock;

class InboundUsesSystemClock {
    Clock clock() {
        return Clock.systemUTC();
    }
}
