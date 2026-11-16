package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out;

import java.util.GregorianCalendar;
import java.util.TimeZone;

class OutboundCreatesGregorianCalendar {
    GregorianCalendar calendar(TimeZone zone) {
        return new GregorianCalendar(zone);
    }
}
