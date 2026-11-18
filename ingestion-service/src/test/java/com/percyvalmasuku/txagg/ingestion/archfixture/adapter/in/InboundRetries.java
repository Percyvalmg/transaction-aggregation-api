package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.in;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.retry.annotation.Retry;

/** Violates: Resilience4j annotations on an inbound adapter, on the class and on a method. */
@Bulkhead(name = "inbound")
class InboundRetries {

    @Retry(name = "inbound")
    void receive() {
        // A fixture: only its annotations matter.
    }
}
