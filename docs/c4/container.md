# C4 level 2: containers

The deployable parts of the system and how they communicate. Three services share only Kafka events ([ADR 0001](../adr/0001-three-services-sharing-only-events.md)); each owns its own database schema ([ADR 0002](../adr/0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md)).

Back: [context](context.md). Decisions: [ADR index](../adr/README.md).

```mermaid
flowchart LR
  CUST(["Customer client"])
  KC["Keycloak<br/>identity provider"]

  subgraph SYS["Transaction Aggregation API"]
    MOCK["mock-sources<br/>Spring Boot<br/>four mock source APIs, failure injection"]
    ING["ingestion-service<br/>Spring Boot<br/>source adapters, canonical store, outbox relay, sync API"]
    CAT["categoriser-service<br/>Spring Boot<br/>categorisation strategies"]
    QRY["query-api<br/>Spring Boot<br/>read model, rollups, overrides, retrieval API"]
    K[("Kafka<br/>transaction.ingested, transaction.categorised")]
    REG["Apicurio Registry<br/>Avro schemas"]
    PG[("PostgreSQL<br/>schemas: ingestion, categoriser, query")]
  end

  FUT["Fraud or rules engine<br/>future"]

  CUST -->|"gets token"| KC
  CUST -->|"POST /syncs, GET /syncs/{id}<br/>HTTPS, JWT"| ING
  CUST -->|"transactions, aggregates, overrides<br/>HTTPS, JWT"| QRY
  ING -->|"poll per source and customer<br/>HTTP"| MOCK
  ING -->|"transactions, outbox, cursors, sync jobs"| PG
  ING -->|"publishes transaction.ingested"| K
  K -->|"transaction.ingested"| CAT
  CAT -->|"publishes transaction.categorised"| K
  CAT -->|"taxonomy copy, rules"| PG
  K -->|"transaction.ingested and transaction.categorised"| QRY
  QRY -->|"read model, rollups, taxonomy copy"| PG
  ING -.->|"schemas"| REG
  CAT -.->|"schemas"| REG
  QRY -.->|"schemas"| REG
  K -.->|"transaction.categorised"| FUT
```

## Containers

| Container | Responsibility | Owns; decided in |
|---|---|---|
| `mock-sources` | Stands in for the four transaction sources. Each endpoint has its own payload shape and pagination scheme. An admin endpoint injects latency and failures per source. | Synthetic source data. [ADR 0004](../adr/0004-one-mock-application-for-the-four-sources.md) |
| `ingestion-service` | Fetches one source for one customer from a cursor, normalises each record to a canonical transaction, deduplicates, and stores the transaction and its event in one database transaction. A relay publishes the stored events. Serves the on-demand sync API. | `ingestion` schema. ADRs [0003](../adr/0003-the-sync-api-lives-in-ingestion-service.md), [0005](../adr/0005-transactional-outbox-with-a-polling-relay.md), [0006](../adr/0006-deduplication-event-key-and-idempotent-consumers.md), [0010](../adr/0010-ingestion-is-scoped-to-one-source-and-one-customer.md) |
| `categoriser-service` | Assigns each ingested transaction a category from the fixed taxonomy and publishes the result. Keeps no per-transaction state. | `categoriser` schema. [ADR 0009](../adr/0009-the-taxonomy-is-a-file-copied-into-each-service-by-migration.md) |
| `query-api` | Builds the read model and daily rollups from both event streams, applies customer overrides, and serves transactions and aggregates. | `query` schema. ADRs [0002](../adr/0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md), [0012](../adr/0012-transactions-are-visible-before-they-are-categorised.md) |
| Kafka | Carries the two event streams, keyed by customer. | |
| Apicurio Registry | Stores the Avro schemas of the events. | [ADR 0008](../adr/0008-avro-events-with-apicurio-registry.md) |
| PostgreSQL | One instance, one schema and one role per service. No service reads another's schema. | |

## External systems

| System | Role |
|---|---|
| Keycloak | Issues access tokens in the local environment. Outside the system boundary. |
| Fraud or rules engine | Future consumer of the categorised events. Not built. |

## A transaction's path

```mermaid
sequenceDiagram
  participant S as mock-sources
  participant I as ingestion-service
  participant K as Kafka
  participant C as categoriser-service
  participant Q as query-api
  I->>S: fetch page (source, customer, cursor)
  I->>I: one transaction: store transactions, outbox rows, cursor
  I->>K: relay publishes transaction.ingested
  K->>Q: transaction.ingested
  Q->>Q: store as awaiting categorisation, adjust rollups
  K->>C: transaction.ingested
  C->>K: transaction.categorised
  K->>Q: transaction.categorised
  Q->>Q: set category unless overridden, adjust rollups
```

## AWS target (described, not deployed)

| Local | AWS |
|---|---|
| Kafka, single broker | MSK, replication factor 3, `min.insync.replicas` 2 |
| PostgreSQL container | RDS PostgreSQL, encrypted at rest |
| Service containers | One ECS service per deployable |
| Two host ports, one per public service | Application Load Balancer: `/syncs` to `ingestion-service`, everything else to `query-api` |
