package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;

/** Allowed: an outbound adapter's call guarded by its own retry, circuit breaker and bulkhead. */
class OutboundGuardedByResilience4j {

    @Retry(name = "outbound")
    @CircuitBreaker(name = "outbound")
    @Bulkhead(name = "outbound")
    String fetch() {
        return "page";
    }
}
