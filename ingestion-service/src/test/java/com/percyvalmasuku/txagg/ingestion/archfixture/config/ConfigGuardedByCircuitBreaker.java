package com.percyvalmasuku.txagg.ingestion.archfixture.config;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;

/** Violates: a Resilience4j annotation on a configuration class. */
@CircuitBreaker(name = "config")
class ConfigGuardedByCircuitBreaker {}
