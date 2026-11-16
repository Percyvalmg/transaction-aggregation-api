package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.in;

import java.time.Clock;

class InboundUsesSystemClock {
    Clock clock() {
        return Clock.systemUTC();
    }
}
