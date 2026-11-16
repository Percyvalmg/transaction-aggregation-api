# Architecture diagrams

Agreed pipeline for SPEC-transaction-aggregation-api. C4-style diagrams are a deliverable of the architecture step and will be added there.

## Pipeline

```
scheduled poll (per source) ─┐
on-demand sync endpoint ─────┤
                             ▼
mock sources ──► source adapters ──► normalise to canonical transaction
(card, EFT/transfer,   (one per source;          (dedupe, idempotent)
 cash voucher, POS)     circuit breaker,                  │
                        bulkhead, timeouts)               ▼
                                           PostgreSQL + transactional outbox
                                                          │
                                                          ▼
                                                        Kafka ──► (future: fraud / rules engine)
                                                          │
                                                          ▼
                                              categorisation consumer
                                     (override > MCC / keyword > uncategorised)
                                                          │
                                                          ▼
                                   PostgreSQL read model + daily rollups ──► REST API
                                                                            (OAuth2, Keycloak)
```

The fraud or rules engine is named only; it is not built.
