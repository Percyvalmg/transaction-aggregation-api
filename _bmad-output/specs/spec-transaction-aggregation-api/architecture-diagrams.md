# Architecture diagrams

Pipeline for SPEC-transaction-aggregation-api. The architecture spine holds the container, sequence and entity diagrams; the reviewer-facing C4 context and container diagrams are in `docs/c4`, and the decision records in `docs/adr`.

## Pipeline

```
scheduled poll (per source and customer) ─┐
on-demand sync (POST /syncs) ─────────────┤
                                          ▼
mock-sources ──► ingestion-service: source adapters ──► canonical transaction
(card, EFT/transfer,   (one per source; circuit breaker,      (dedupe, idempotent)
 cash voucher, POS)     bulkhead, timeouts)                           │
                                                                      ▼
                                              PostgreSQL (ingestion schema) + outbox
                                                                      │ relay
                                                                      ▼
                                             Kafka: transaction.ingested ─────────────┐
                                                                      │               │
                                                                      ▼               │
                                                         categoriser-service          │
                                                  (MCC / keyword > Uncategorised)     │
                                                                      │               │
                                                                      ▼               │
                         (future: fraud / rules engine) ◄── Kafka: transaction.categorised
                                                                      │               │
                                                                      ▼               ▼
                                                   query-api: read model + daily rollups
                                             (awaiting categorisation > categorised; override wins)
                                                                      │
                                                                      ▼
                                                      REST API (OAuth2, Keycloak)
```

The query API shows a transaction as awaiting categorisation when the ingested event arrives and sets its category when the categorised event arrives. It alone writes the read model.

The fraud or rules engine is named only; it is not built.
