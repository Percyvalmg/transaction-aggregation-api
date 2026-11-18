package com.percyvalmasuku.txagg.ingestion.archfixture.application;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

class ApplicationUsesResilience4j {
    CallNotPermittedException refused;
}
