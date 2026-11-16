# 0007. Resilience4j for source adapter resilience

- Status: accepted
- Date: 2026-11-16

## Context

Each source adapter must be isolated from the others with a circuit breaker, a bulkhead and timeouts. Spring Framework 7 provides retry and concurrency limits but no circuit breaker.

## Decision

Use Resilience4j 2.4.0 through its Spring Boot 4 starter. Each source has its own named circuit breaker and bulkhead, configured in application properties, and its own HTTP client with connect and response timeouts. Resilience4j annotations appear only on outbound adapter classes. Retries apply only to the idempotent page fetch. A Resilience4j time limiter is not used: it needs an asynchronous port, and the client timeouts already bound each call.

Tested: spikes on 2026-11-16 showed one adapter's breaker opening and its bulkhead filling while another adapter stayed healthy, and the circuit breaker, bulkhead and retry annotations all working on Spring Boot 4.1.2.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Resilience4j used programmatically, without the starter | No dependency on the starter. Rejected once the Boot 4 starter was confirmed released and working; annotations with external configuration are less code. |
| Spring Framework's built-in resilience features | No extra dependency. Rejected because there is no circuit breaker. |

## Consequences

- Breaker and bulkhead metrics reach Micrometer without extra code.
- Cost: one more library, and the annotations work through a proxy, so they apply only to calls made from another bean.
