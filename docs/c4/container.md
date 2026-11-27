# C4 level 2: containers

The deployable parts of the system and how they communicate. Three services share only Kafka events ([ADR 0001](../adr/0001-three-services-sharing-only-events.md)); each owns its own database schema ([ADR 0002](../adr/0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md)).

Back: [context](context.md). Decisions: [ADR index](../adr/README.md).

```mermaid
flowchart LR
  CUST(["Customer client"])
  OPS(["Operator"])
  KC["Keycloak<br/>identity provider<br/>host port 8180"]

  subgraph SYS["Transaction Aggregation API"]
    MOCK["mock-sources<br/>Spring Boot, host port 8082<br/>four mock source APIs, failure injection"]
    ING["ingestion-service<br/>Spring Boot, host port 8081<br/>source adapters, canonical store, outbox relay, sync API"]
    CAT["categoriser-service<br/>Spring Boot, no host port<br/>categorisation strategies"]
    QRY["query-api<br/>Spring Boot, host port 8080<br/>read model, rollups, retrieval API"]
    K[("Kafka<br/>one KRaft broker")]
    REG["Apicurio Registry<br/>Avro schemas"]
    PG[("PostgreSQL<br/>schemas: ingestion, categoriser, query, registry")]
    OTEL["grafana/otel-lgtm<br/>OTLP backend, Grafana on host port 3000"]
  end

  FUT["Fraud or rules engine<br/>future"]

  CUST -->|"gets token"| KC
  CUST -->|"POST /syncs, GET /syncs/{id}<br/>HTTP, JWT"| ING
  CUST -->|"transactions, taxonomy, aggregates<br/>HTTP, JWT"| QRY
  ING -.->|"signing keys"| KC
  QRY -.->|"signing keys"| KC
  ING -->|"poll per source and customer<br/>HTTP"| MOCK
  ING -->|"transactions, outbox, cursors, sync jobs, customer registry"| PG
  ING -->|"txagg.transaction.ingested.v1"| K
  K -->|"txagg.transaction.ingested.v1"| CAT
  CAT -->|"txagg.transaction.categorised.v1"| K
  CAT -->|"taxonomy copy, MCC map, keyword rules, ruleset version"| PG
  K -->|"txagg.transaction.ingested.v1<br/>txagg.transaction.categorised.v1"| QRY
  QRY -->|"read model, rollups, taxonomy copy"| PG
  REG -->|"registry schema"| PG
  ING -.->|"schemas"| REG
  CAT -.->|"schemas"| REG
  QRY -.->|"schemas"| REG
  ING -.->|"traces, metrics over OTLP"| OTEL
  CAT -.-> OTEL
  QRY -.-> OTEL
  MOCK -.-> OTEL
  OPS -->|"traces, metrics"| OTEL
  K -.->|"txagg.transaction.categorised.v1"| FUT
```

## Containers

| Container | Responsibility | Owns; decided in |
|---|---|---|
| `mock-sources` | Stands in for the four transaction sources. Each endpoint has its own payload shape and pagination scheme. An admin endpoint injects latency and failures per source. | Synthetic source data. [ADR 0004](../adr/0004-one-mock-application-for-the-four-sources.md) |
| `ingestion-service` | Fetches one source for one customer from a cursor, normalises each record to a canonical transaction, deduplicates, and stores the transaction and its event in one database transaction. A relay publishes the stored events. Serves the on-demand sync API. | `ingestion` schema. ADRs [0003](../adr/0003-the-sync-api-lives-in-ingestion-service.md), [0005](../adr/0005-transactional-outbox-with-a-polling-relay.md), [0006](../adr/0006-deduplication-event-key-and-idempotent-consumers.md), [0010](../adr/0010-ingestion-is-scoped-to-one-source-and-one-customer.md), [0015](../adr/0015-one-overall-sync-status-from-the-per-source-outcomes.md) |
| `categoriser-service` | Assigns each ingested transaction a category from the fixed taxonomy and publishes the result. Keeps no per-transaction state. Has no public API. | `categoriser` schema. ADRs [0009](../adr/0009-the-taxonomy-is-a-file-copied-into-each-service-by-migration.md), [0016](../adr/0016-the-categorisation-strategy-follows-the-presence-of-an-mcc.md) |
| `query-api` | Builds the read model and daily rollups from both event streams and serves transactions, the taxonomy and aggregates. A customer can override a category (`PUT /transactions/{id}/category`, Story 5.4), which no later categorisation changes, and search their transactions by text (`q`, Story 5.3). | `query` schema. ADRs [0002](../adr/0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md), [0012](../adr/0012-transactions-are-visible-before-they-are-categorised.md), [0017](../adr/0017-search-is-an-ilike-substring-match-scoped-to-the-customer.md) |
| Kafka | One KRaft broker. Carries `txagg.transaction.ingested.v1` and `txagg.transaction.categorised.v1`, keyed by customer id, plus one dead-letter topic per consuming group: `txagg.transaction.ingested.v1.txagg.categoriser.dlt`, `txagg.transaction.ingested.v1.txagg.query.dlt` and `txagg.transaction.categorised.v1.txagg.query.dlt`. Topics are declared by their producer; auto-creation is off. | |
| Apicurio Registry | Stores the Avro schemas of the events, with a global `BACKWARD` compatibility rule. Keeps them in PostgreSQL, in its own `registry` schema. | [ADR 0008](../adr/0008-avro-events-with-apicurio-registry.md) |
| PostgreSQL | One instance, one schema and one role per service, plus the registry's. No service reads another's schema. Plain JDBC, no JPA. | [ADR 0014](../adr/0014-plain-jdbc-over-jpa.md) |
| `otel-lgtm` | Receives traces and metrics from every service over OTLP and shows them in Grafana. Logs are not exported; they are structured JSON on each container's output. | |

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

## Host ports

Every published port binds to `127.0.0.1` and can be changed in `.env`: `query-api` 8080, `ingestion-service` 8081, `mock-sources` 8082, Keycloak 8180, Grafana 3000. PostgreSQL, Kafka, the registry and `categoriser-service` are reachable only inside the compose network.

## AWS target

Not deployed. How these containers map to MSK, RDS, ECS and an Application Load Balancer is in [production.md](../production.md#aws-target).
