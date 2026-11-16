package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out;

class OutboundReadsCurrentTimeMillis {
    long millis() {
        return System.currentTimeMillis();
    }
}
