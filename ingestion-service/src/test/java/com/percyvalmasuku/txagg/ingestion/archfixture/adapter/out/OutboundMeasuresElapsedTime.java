package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out;

/** Allowed: nanoTime measures elapsed time, it is not a clock. */
class OutboundMeasuresElapsedTime {
    long elapsedSince(long start) {
        return System.nanoTime() - start;
    }
}
