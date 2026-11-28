---
name: 'Transaction Aggregation API'
type: architecture-spine
purpose: build-substrate
altitude: feature
paradigm: 'event-driven services (transactional outbox, event-carried state transfer, CQRS read model) built as hexagonal services'
scope: 'whole system: platform, contracts, mock-sources, ingestion-service, categoriser-service, query-api'
status: final
created: '2026-11-16'
updated: '2026-11-16'
binds: [CAP-1, CAP-2, CAP-3, CAP-4, CAP-5, CAP-6, CAP-7, CAP-8, CAP-9, CAP-10, CAP-11, CAP-12]
sources:
  - ../../../specs/spec-transaction-aggregation-api/SPEC.md
  - ../../../specs/spec-transaction-aggregation-api/stack.md
  - ../../../specs/spec-transaction-aggregation-api/category-taxonomy.md
  - ../../../specs/spec-transaction-aggregation-api/architecture-diagrams.md
companions:
  - SPIKE-01-stack-validation.md
  - SPIKE-02-open-questions.md
---

# Architecture Spine — Transaction Aggregation API

## Design Paradigm

Event-driven services. Three services share nothing but Kafka events; each event carries the full state its consumers need. Inside a service the shape is hexagonal (ports and adapters).

| Layer | Package under `com.percyvalmasuku.txagg.<service>` | Holds |
| --- | --- | --- |
| Domain | `domain` | Entities, value objects, rules. No framework imports. |
| Application | `application` | Use cases and ports (interfaces). Depends on `domain` only. |
| Inbound adapters | `adapter.in.{rest,kafka,scheduler}` | Controllers, listeners, schedulers. Call `application`. |
| Outbound adapters | `adapter.out.{source,persistence,messaging}` | Source clients, repositories, outbox, producers. Implement ports. |
| Wiring | `config` | Spring configuration only. |

```mermaid
flowchart LR
  AIN[adapter.in] --> APP[application]
  AIN --> DOM[domain]
  AOUT[adapter.out] --> APP
  AOUT --> DOM
  APP --> DOM
  AIN --> CON[contracts]
  AOUT --> CON
  CFG[config] --> AIN
  CFG --> AOUT
  CFG --> APP
  CFG --> DOM
  CFG --> CON
  AIN -.->|query-api read endpoints only| AOUT
```

An arrow means "may depend on". Anything not drawn is forbidden.

## Invariants & Rules

### AD-1 — Deployables and what they share

- **Binds:** all
- **Prevents:** in-process calls or shared classes between pipeline stages; a shared domain library coupling releases.
- **Rule:** Four deployables in one Maven reactor: `ingestion-service`, `categoriser-service`, `query-api`, `mock-sources`. The `contracts` module holds only: Avro schemas, topic-name constants, the shared Kafka client properties file, the taxonomy file, the four source API descriptions, and the demo customer fixture. The `telemetry` module holds only telemetry code the Kafka services must not let drift (Story 7.1): the span exporter that keeps an exception's type and drops its message (AD-14), auto-configured, and the listener's retried and dead-lettered record counters; no domain code, no event handling. A service module depends on `contracts`, on `telemetry` and on no other module, in any scope. Services communicate at runtime only through the topics in AD-5; there is no service-to-service HTTP. Only ingestion's source adapters call `mock-sources`.

### AD-2 — One schema, one owner

- **Binds:** CAP-3, CAP-5, CAP-6, CAP-7, CAP-9
- **Prevents:** two services writing one table; a service reading another's tables instead of its events.
- **Rule:** One PostgreSQL instance, one schema and one database role per service (`ingestion`, `categoriser`, `query`). Each role owns its schema and has no privilege on any other schema or on `public`. No cross-schema SQL, foreign key or view. Each service connects as its role with its schema as the current schema, and runs its own Flyway migrations there, with its own history table. Ownership:

| Schema | Owns |
| --- | --- |
| `ingestion` | canonical transaction, outbox, source cursor, sync job, customer registry |
| `categoriser` | taxonomy copy, MCC map, keyword rules, ruleset version |
| `query` | transaction read model, category override state, daily rollups, taxonomy copy |

### AD-3 — One ingestion path, idempotent

- **Binds:** CAP-2, CAP-3, CAP-4
- **Prevents:** separate scheduled and on-demand code paths; duplicate or silently dropped canonical transactions; a cursor moving backwards; late records never fetched.
- **Rule:** The only ingestion unit of work is "fetch one source for one customer from its cursor". Scheduled polling and on-demand sync both invoke that one application use case. One cursor row exists per `(source, customer_id)`, inserted on first use. A unit claims its cursor row for its duration with a lease, not a row lock, because each page commits separately: one conditional `UPDATE` sets `locked_until` where it is null or in the past. The lease (`txagg.ingestion.cursor-lease`, default 2 minutes) is extended in each page's transaction, cleared when the unit ends, and expires by itself after a crash. A unit whose claim fails does not run. A cursor is an opaque string that the adapter derives from the source's position; it follows the source's arrival sequence, never transaction time, and only moves forward. A canonical transaction is unique on `(source, source_txn_id)` and inserted with `ON CONFLICT DO NOTHING`; its UUID is generated at first insert and never changes. For each fetched page, the transaction rows, their outbox rows and the cursor advance commit in one local transaction. A canonical transaction is immutable after insert.

### AD-4 — Publish only through the outbox

- **Binds:** CAP-5
- **Prevents:** dual writes (store, then send); a second relay style; lost or phantom events.
- **Rule:** A service that stores state and publishes an event about it writes the event to its own `outbox` table in the same local transaction as the state. Only the outbox relay calls Kafka. The relay locks a batch with `FOR UPDATE SKIP LOCKED` ordered by id, sends, waits for every acknowledgement, then marks the rows published, all in one transaction; any failure rolls back and leaves the rows pending. One relay instance is active per service. Delivery is at-least-once. The categoriser stores no per-transaction state, so it uses no outbox: it produces the categorised event and commits the consumed offset only after the produce is acknowledged.

### AD-5 — Event contracts

- **Binds:** CAP-3, CAP-5, CAP-6, CAP-11
- **Prevents:** producers keying or serialising differently; a consumer needing a second topic or a lookup to understand an event; read-model content depending on which event arrived first.
- **Rule:**

| Topic | Sole producer | Consumer groups |
| --- | --- | --- |
| `txagg.transaction.ingested.v1` | ingestion-service | `txagg.categoriser`, `txagg.query` |
| `txagg.transaction.categorised.v1` | categoriser-service | `txagg.query` |
| `<topic>.<group>.dlt` | the consuming service | none in this build |

The record key is the customer id as a lower-case UUID string. Values are Avro specific records generated from `contracts`, registered as `<topic>-value` under a global `BACKWARD` rule. The schema id travels in the record value, not in headers. Every service imports the Kafka client properties file from `contracts` (serialisers, registry serde settings, `acks=all`, idempotence, `auto.offset.reset=earliest`) and overrides none of its keys. A breaking change means a new `.vN` topic. An additive change adds an optional field with a default, and consumers are deployed before producers.

Both events embed one shared record, `CanonicalTransaction`: `transactionId`, `customerId`, `source`, `sourceTxnId`, `amount`, `currency`, `direction`, `transactedAt` (when the transaction happened at the source), `description`, `mcc` (nullable, card only), `maskedCardRef` (nullable, last four digits only, as `****1234`). The categoriser copies it unmodified. Each event also has `eventId` (unique per emitted event) and `occurredAt` (when the producing service created the event). The categorised event adds `categoryCode`, `strategyId` and `rulesetVersion`. Events carry category codes, never names. No schema, event or rule carries a customer type or segment.

### AD-6 — Consumers are idempotent and order-tolerant

- **Binds:** CAP-3, CAP-5, CAP-6, CAP-7, CAP-8
- **Prevents:** double-applied redeliveries; a read model that depends on the order of two topics; an old categorisation overwriting a newer one; an outage turning into permanently missing data.
- **Rule:** Every handler gives the same end state when an event is delivered twice or when the two topics arrive in either order. In query-api:

| Event | Row absent | Row present |
| --- | --- | --- |
| ingested | insert with status `PENDING` | no change |
| categorised | insert with category, status `CATEGORISED` | if status is `OVERRIDDEN`: no change. Otherwise set category and status `CATEGORISED` only when the event's `rulesetVersion` is greater than or equal to the stored one |

The categoriser is a pure function of the event and the current ruleset. `rulesetVersion` is an integer owned by the categoriser and raised by migration whenever the MCC map or keyword rules change. Only failures that retrying cannot fix (an event that cannot be deserialised or fails validation) go to the dead-letter topic. Infrastructure failures (database, registry, broker) are retried with backoff without limit and hold the partition.

### AD-7 — Category state has one owner

- **Binds:** CAP-6, CAP-7, CAP-8, CAP-9
- **Prevents:** override precedence implemented in two places; "awaiting categorisation" confused with "Uncategorised".
- **Rule:** query-api alone owns the category a customer sees. A read-model transaction has `categorisationStatus` of `PENDING`, `CATEGORISED` or `OVERRIDDEN`. `PENDING` has no category and is never reported as `UNCATEGORISED`. An override is written only by query-api, to one transaction owned by the caller, with a category code that exists in the taxonomy; it sets status `OVERRIDDEN` and is allowed on a `PENDING` transaction. No event ever changes an `OVERRIDDEN` transaction's category. The categoriser runs an ordered chain of `CategorisationStrategy` implementations; the first match wins; the last is a fallback that returns `UNCATEGORISED`, so the categoriser never emits a null category. A new strategy is added by registering an implementation, without editing existing ones. The slot ahead of the global rules is reserved for per-customer merchant rules.

### AD-8 — Taxonomy is a file, copied by migration

- **Binds:** CAP-6, CAP-7, CAP-9
- **Prevents:** two diverging taxonomy definitions; category names frozen into events or history.
- **Rule:** The taxonomy lives in one file in `contracts`: group code, category code, display names and an `excludedFromSpend` flag. Every category has a group; `UNCATEGORISED` is the only category of the group `UNCATEGORISED`. Only `TRANSFERS` is excluded from spend. Codes are upper snake case, stable, never renamed or reused. `categoriser-service` and `query-api` each seed their own table from that file by their own migration, and each has a test that fails when its table differs from the file. Events and stored transactions hold the category code; only query-api resolves display names. The MCC map and keyword rules are private to the categoriser.

### AD-9 — Rollups move with the read model

- **Binds:** CAP-7, CAP-9
- **Prevents:** aggregates that disagree with the transaction list; an override racing a categorised event; two definitions of a business day or of spend.
- **Rule:** Daily rollups are keyed by `(customer_id, business_date, currency, source, direction, category_code)`, with pending amounts held under a distinct pending marker, not a category. `business_date` is `transactedAt` converted in the configured zone (`txagg.business-zone`, default `Africa/Johannesburg`) by one function in query-api. Every transition of a read-model transaction (insert, categorisation, override) locks that row, computes the rollup change from the row's state before and after, and applies both in one database transaction; a transition that changes nothing changes no rollup. Aggregate endpoints read rollups only. Totals:

| Figure | Counts |
| --- | --- |
| Spend, in any breakdown | `DEBIT` amounts with status `CATEGORISED` or `OVERRIDDEN` whose category is not `excludedFromSpend` |
| Awaiting categorisation | `PENDING` amounts, reported beside spend and inside no category or group total |
| Cash flow (inflow, outflow, net) | every transaction, whatever its status or category |

Group totals come from joining rollups to the taxonomy. There is no currency conversion: every aggregate is reported per currency.

### AD-10 — Identity and tenancy

- **Binds:** CAP-4, CAP-7, CAP-8, CAP-9, CAP-10
- **Prevents:** two public services validating tokens differently; a caller-supplied customer id being trusted; a token that works against one service and not the other.
- **Rule:** `ingestion-service` and `query-api` are both OAuth2 resource servers validating JWTs from the Keycloak realm `txagg`, with audience `txagg-api`. Both set the same three Spring Boot properties: `jwk-set-uri` (Keycloak's in-network address, for keys), `issuer-uri` (the issuer as a client outside compose sees it, compared as a string and never called) and `audiences`. Keycloak's hostname is fixed to that outside address. The customer id comes only from the `customer_id` claim, a UUID set by a realm mapper from a user attribute, never from path, query or body. Every customer-facing query and command is filtered by that id. A resource belonging to another customer is answered with `404`. Realm users are synthetic demo fixtures; no real credential or key is committed.

### AD-11 — Sync belongs to ingestion

- **Binds:** CAP-4
- **Prevents:** sync state duplicated in query-api; two concurrent syncs for one customer; a race on the cooldown.
- **Rule:** `POST /syncs` and `GET /syncs/{id}` are served by `ingestion-service`. `POST` returns `202` with `Location: /syncs/{id}`. At most one in-flight sync per customer, enforced by a unique partial index, not by application locking; a request while one is in flight returns that sync. A request inside the cooldown after the last completion (`txagg.sync.cooldown`, default 60 s) gets `429` with `Retry-After`. A sync runs the AD-3 unit once per source for the calling customer, each source isolated from the others, and records a status per source of `IN_PROGRESS`, `DONE` or `FAILED`. A source whose unit is already running under AD-3 is reported `IN_PROGRESS` while the sync retries the claim; once it holds the claim the sync runs its own unit and reports that run's outcome. A claim not obtained within `txagg.sync.source-wait` (default 30 s) ends that source as `FAILED`. A sync is complete only when its outbox rows are published; it does not wait for categorisation, and the API documentation says so.

### AD-12 — Source contract, adapters and resilience

- **Binds:** CAP-1, CAP-2, CAP-11
- **Prevents:** mocks and adapters inventing different source APIs; a shared breaker or thread pool across sources; resilience or source formats leaking into the rules; two customers' records colliding on one id.
- **Rule:** Each source (`CARD`, `EFT`, `CASH_VOUCHER`, `POS`) has one OpenAPI description in `contracts`, written before either side is built. It fixes the path, payload shape, pagination scheme, customer parameter, timestamp zone and how direction is expressed. The four differ in shape and pagination. Every source returns records in arrival order and issues transaction ids unique across all customers of that source. `mock-sources` is one application implementing the four descriptions, plus an admin endpoint that injects latency and failures per source. No source payload contains a full card number, and all mock data is synthetic.

  Ingestion defines one port, `TransactionSource`: fetch a page for a customer from a cursor, return canonical candidates and the next cursor. Each source has one adapter in its own package under `adapter.out.source`, with its own HTTP client, its own connect and response timeouts, and its own named Resilience4j circuit breaker and bulkhead. Resilience annotations appear only on `adapter.out` classes. Retries apply only to the idempotent page fetch. The adapter maps the source format to canonical, converting timestamps to UTC and direction to `CREDIT` or `DEBIT`. Sources are polled on independent executions, so a hung source cannot delay another. Each adapter's contract test runs against the packaged `mock-sources` image, never a stub.

### AD-13 — Layering is enforced

- **Binds:** all services
- **Prevents:** three services in three styles; source-specific branches in business rules.
- **Rule:** `ingestion-service` and `categoriser-service` follow the paradigm table in full. `query-api` uses the same packages; its read endpoints may call a query class in `adapter.out.persistence` directly, while its writes (projection, override, rollup) go through `application`. `domain` and `application` import nothing from Spring Web, Spring Kafka, JDBC, JPA or Resilience4j. Each service has an ArchUnit test that fails the build on a violation of the dependency diagram.

### AD-14 — Observability without personal data

- **Binds:** CAP-11
- **Prevents:** a trace that breaks at the outbox; personal data in logs or traces.
- **Rule:** All services export OpenTelemetry traces and metrics over OTLP. The W3C `traceparent` of the ingest span is saved in a column on the outbox row when it is written and set as the `traceparent` record header by the relay; listeners run with observation enabled and continue that trace. Logs are structured JSON. Logs, span attributes and metric tags may carry only `transactionId`, `customerId`, `syncId`, `source`, `eventId` and category codes; never descriptions, names, account numbers or card references. Each service exposes liveness and readiness through Actuator, with readiness reflecting its database and Kafka; Kafka readiness is a health indicator each service supplies, since Boot provides none. Ingestion publishes per-source outcome metrics tagged by `source`.

### AD-15 — Shared bootstrap has one owner

- **Binds:** CAP-12, all
- **Prevents:** shared files written by several units; a first `docker compose up` that fails on roles, topics or mismatched demo identities.
- **Rule:** A `platform` unit owns everything shared outside `contracts`:

| Shared thing | Single definition |
| --- | --- |
| Reactor `pom.xml`, root `Dockerfile`, `compose.yaml`, `.env.example`, CI workflow | repository root |
| Database roles and schemas | one init script under `infra/postgres`, used by compose and by every integration test |
| Keycloak realm (`txagg`, audience mapper, `customer_id` attribute mapper, user profile that keeps the attribute, demo users) | one realm file under `infra/keycloak` |
| Registry compatibility rule (`BACKWARD`, global) | `APICURIO_RULES_GLOBAL_COMPATIBILITY` on the registry container, in `compose.yaml` and in integration tests; the registry enforces nothing by default |
| Cross-service tests | `e2e-tests` module, run against the compose stack |

Topics are declared by their sole producer and dead-letter topics by their consumer; broker auto-creation is off. Demo customer ids exist once, in the fixture in `contracts`; the realm users, the ingestion customer registry seed and the mock data all use exactly those ids, and an `e2e-tests` check fails when they differ. The mock data is categorisable by the seeded rules: the same suite asserts that demo transactions land in several categories.

## Consistency Conventions

| Concern | Convention |
| --- | --- |
| Naming | Base package `com.percyvalmasuku.txagg.<ingestion\|categoriser\|query\|mocks\|contracts>`. Avro namespace `com.percyvalmasuku.txagg.contracts.events`. Topics `txagg.<entity>.<event>.v<N>`. Consumer groups `txagg.<service>`. Tables and columns snake case, singular table names. Enum values and category codes upper snake case. JSON fields camel case. |
| Ids | UUID everywhere; a lower-case string in JSON, Avro and Kafka keys. |
| Money | Positive magnitude plus `direction` (`CREDIT` in, `DEBIT` out, relative to the customer) plus ISO 4217 `currency`, default `ZAR`. `numeric(19,4)` in PostgreSQL, Avro `decimal(19,4)`, a decimal string in JSON. `BigDecimal` in Java; no floating point. |
| Time | `timestamptz` in UTC in storage and `timestamp-millis` in Avro. API responses use ISO 8601 with the business-zone offset. Code takes the time from an injected `Clock`. |
| Card data | No full card number in any payload, table, event, log or response. The only card field is `maskedCardRef`. |
| API | Paths carry no version. Version is the `API-Version` request header, resolved by Spring Framework's built-in API versioning and set in both public services with `spring.mvc.apiversion.use.header=API-Version` and `spring.mvc.apiversion.default=1`; absent means `1`. Each endpoint has one live version in this build. Errors are RFC 9457 `application/problem+json`, including `401` and `403`, for which each public service supplies the same authentication entry point and access-denied handler. Lists use keyset pagination (`cursor`, `limit`), ordered by `transactedAt` then `id`, both descending. |
| Mutation | State changes go through an `application` use case in one local transaction. No distributed transactions. |
| Config | Environment variables bound to `txagg.*` properties. No secrets in the repository; `.env.example` documents the variables. |
| Avro | Every service and test JVM sets `org.apache.avro.SERIALIZABLE_PACKAGES` to the Avro namespace. |
| Tests | Unit: no container, class ends in `Test`. Integration: Testcontainers with the compose images and the shared init script, class ends in `IT`. Contract: ingestion adapters against the `mock-sources` image. API: each public service over HTTP with signed test tokens, covering `401`, tenancy and versioning. End to end: `e2e-tests` against compose, covering source isolation, one trace across the pipeline, and the reviewer walkthrough. |
| Build order | Package and unit tests, then images, then integration, contract and API tests, then end to end. CI and the README use the same order. |
| Packaging | One multi-stage `Dockerfile` at the repository root, selecting the service with a `MODULE` build argument. `docker compose up` builds and starts everything. |
| Documentation | `README.md` at the root: build, run, test, and the token and API calls of the reviewer walkthrough. `docs/c4`: context and container diagrams. `docs/adr`: one record per decision in this spine that has a rejected alternative. `docs/openapi`: one committed description per public service, generated by springdoc and checked by a test. `docs/data-protection.md`: data is synthetic; POPIA applies in production; data minimisation; retention is policy-driven, financial records typically kept five years; encryption in transit and at rest on the AWS target; access limited to the owning customer. |

## Stack

| Name | Version |
| --- | --- |
| Java (Temurin) | 25 |
| Spring Boot | 4.1.2 |
| Maven | 3.9.16 (wrapper) |
| Spring for Apache Kafka | 4.1.2 (Boot-managed) |
| Kafka clients | 4.2.2 (Boot-managed) |
| Apache Kafka image (`apache/kafka`, KRaft) | 4.2.2 |
| PostgreSQL image | 18.7 |
| Flyway (`flyway-core` and `flyway-database-postgresql`) | 12.4.0 (Boot-managed) |
| Apache Avro | 1.12.2 |
| Apicurio Registry image and Avro serde | 3.3.4 |
| Resilience4j (`resilience4j-spring-boot4`) | 2.4.0 |
| Keycloak image | 26.8.2 |
| springdoc-openapi | 3.2.0 |
| ArchUnit | 1.5.1 |
| Testcontainers | 2.0.5 |
| OpenTelemetry (`spring-boot-starter-opentelemetry`) | Boot-managed |
| OTLP backend image (`grafana/otel-lgtm`) | 0.41.0 |

## Structural Seed

### Containers

```mermaid
flowchart LR
  CUST([Customer client])
  KC[Keycloak]
  subgraph SYS[Transaction Aggregation API]
    MOCK[mock-sources]
    ING[ingestion-service]
    CAT[categoriser-service]
    QRY[query-api]
    K[(Kafka)]
    REG[Apicurio Registry]
    PG[(PostgreSQL: schemas ingestion, categoriser, query)]
  end
  FUT[Fraud or rules engine: future]
  CUST -->|token| KC
  CUST -->|POST and GET /syncs| ING
  CUST -->|transactions, aggregates, overrides| QRY
  ING -->|poll per source and customer| MOCK
  ING -->|ingestion schema and outbox| PG
  ING -->|transaction.ingested| K
  K -->|transaction.ingested| CAT
  CAT -->|transaction.categorised| K
  K -->|ingested and categorised| QRY
  CAT -->|categoriser schema| PG
  QRY -->|query schema| PG
  ING -.-> REG
  CAT -.-> REG
  QRY -.-> REG
  K -.->|transaction.categorised| FUT
```

### Pipeline

```mermaid
sequenceDiagram
  participant S as mock-sources
  participant I as ingestion-service
  participant K as Kafka
  participant C as categoriser-service
  participant Q as query-api
  I->>S: fetch page (source, customer, cursor)
  I->>I: one transaction: insert transactions, outbox rows, advance cursor
  I->>K: relay publishes transaction.ingested
  K->>Q: ingested
  Q->>Q: insert PENDING, adjust rollups
  K->>C: ingested
  C->>K: transaction.categorised
  K->>Q: categorised
  Q->>Q: set category unless OVERRIDDEN, adjust rollups
```

### Core entities

```mermaid
erDiagram
  CUSTOMER_REGISTRY ||--o{ SOURCE_CURSOR : "polled per source"
  CUSTOMER_REGISTRY ||--o{ SYNC_JOB : requests
  SYNC_JOB ||--|{ SYNC_SOURCE_STATUS : tracks
  CANONICAL_TRANSACTION ||--|| OUTBOX : "published by"
  READ_TRANSACTION }o--o| CATEGORY : "has when categorised"
  CATEGORY_GROUP ||--|{ CATEGORY : contains
  DAILY_ROLLUP }o--o| CATEGORY : "bucketed by"
  MCC_MAPPING }o--|| CATEGORY : "maps to"
  KEYWORD_RULE }o--|| CATEGORY : "maps to"
```

`CUSTOMER_REGISTRY`, `SOURCE_CURSOR`, `SYNC_JOB`, `SYNC_SOURCE_STATUS`, `CANONICAL_TRANSACTION` and `OUTBOX` are in the `ingestion` schema. `MCC_MAPPING` and `KEYWORD_RULE` are in `categoriser`. `READ_TRANSACTION` and `DAILY_ROLLUP` are in `query`. `CATEGORY_GROUP` and `CATEGORY` exist once in `categoriser` and once in `query`.

### Source tree

```text
transaction-aggregation-api/
  README.md
  pom.xml                 # reactor and dependency management
  Dockerfile              # multi-stage, MODULE build argument
  compose.yaml            # full local system
  .env.example
  infra/                  # postgres init script, keycloak realm
  contracts/              # Avro schemas, topics, Kafka properties, taxonomy, source APIs, demo fixture
  telemetry/              # type-only span export, listener record counters (no domain code)
  mock-sources/           # four mock endpoints and failure injection
  ingestion-service/      # source adapters, canonical store, outbox, relay, /syncs
  categoriser-service/    # strategies, rules, ingested -> categorised
  query-api/              # projections, rollups, overrides, retrieval API
  e2e-tests/              # cross-service suite against compose
  docs/                   # c4, adr, openapi, data-protection
  .github/workflows/      # CI
```

### Environments

| Environment | Shape |
| --- | --- |
| Local and reviewer | `docker compose up`: PostgreSQL, Kafka (single broker, replication factor 1), Apicurio Registry, Keycloak with the imported realm, an OTLP backend, `mock-sources`, and the three services. The PostgreSQL volume mounts at `/var/lib/postgresql`, the data path from version 18. `query-api` and `ingestion-service` are published on separate host ports. One instance of each service. |
| CI | GitHub Actions, in the build order above. Nothing is deployed. |
| AWS target, described only | MSK (replication factor 3, `min.insync.replicas` 2), RDS PostgreSQL, one ECS service per deployable, an Application Load Balancer routing `/syncs` to ingestion and all other paths to query-api, encryption in transit and at rest. |

## Capability → Architecture Map

| Capability | Lives in | Governed by |
| --- | --- | --- |
| CAP-1 mock sources | `mock-sources`, source APIs in `contracts` | AD-1, AD-12, AD-15 |
| CAP-2 isolated ingestion | `ingestion-service` `adapter.out.source`, scheduler | AD-3, AD-12 |
| CAP-3 normalise, dedupe, idempotent | `ingestion-service` `application`, `adapter.out.persistence` | AD-2, AD-3, AD-5, AD-6 |
| CAP-4 polling and on-demand sync | `ingestion-service` `adapter.in.scheduler`, `adapter.in.rest` | AD-3, AD-10, AD-11 |
| CAP-5 store and publish cannot drift | `ingestion-service` outbox and relay | AD-2, AD-4, AD-5, AD-6 |
| CAP-6 categorisation | `categoriser-service`; status in `query-api` | AD-2, AD-5, AD-6, AD-7, AD-8 |
| CAP-7 customer override | `query-api` `application` | AD-2, AD-6, AD-7, AD-9, AD-10 |
| CAP-8 transaction retrieval | `query-api` `adapter.in.rest`, query classes | AD-6, AD-7, AD-10, AD-13, API convention |
| CAP-9 aggregates | `query-api` rollups | AD-2, AD-7, AD-8, AD-9, AD-10 |
| CAP-10 authentication and tenancy | `ingestion-service`, `query-api`, Keycloak realm | AD-10, AD-15 |
| CAP-11 observability | all services | AD-5, AD-12, AD-14 |
| CAP-12 one-command start-up | `platform`: `README.md`, `Dockerfile`, `compose.yaml`, `infra`, `e2e-tests`, CI | AD-15; Packaging, Build order, Config and Documentation conventions |

## Open Questions

SPIKE-02 closed the questions SPIKE-01 left. These remain for the first platform epic.

| Question | Fallback if it fails |
| --- | --- |
| Does `docker compose up` behave as the Testcontainers runs did: PostgreSQL 18 volume path, start-up order, and a token from the host accepted by services inside the network? | Adjust compose only; AD-10 and AD-15 stay as written. **Closed by Story 1.8, see below.** |
| Do ingestion's contract tests run against the packaged `mock-sources` image within the build order? | Build the image in a preceding step of the same Maven run. **Closed: yes. In CI the step "Images" runs before "Integration and contract tests", where `CardSourceContractIT`, `EftSourceContractIT`, `CashVoucherSourceContractIT` and `PosSourceContractIT` run against the `mock-sources` image (recorded by Story 7.2, 2026-11-21).** |
| Does the relay's own span link to the ingest trace in the OTLP backend? | Link spans by `eventId`. **Closed by Story 7.1 (2026-11-27): linked. The relay starts a producer span as a child of the store span named by the row's `traceparent` and sends that span as the record header; `TraceE2EIT` finds the fetch, store, relay, categoriser and both projections in one trace in Tempo.** |

**Compose behaviour, closed by Story 1.8 (2026-11-17).** It behaves as the Testcontainers runs did;
AD-10 and AD-15 stand unchanged.

- PostgreSQL 18 volume path: the volume at `/var/lib/postgresql` works; the image keeps its data in
  `/var/lib/postgresql/18/docker`, and a restart on the existing volume skips the init script and
  reruns every service's Flyway migrations as no-ops.
- Start-up order: `depends_on` with `service_healthy` is enough; `docker compose up --wait` returns
  with all nine services healthy and no service restarting.
- Host-issued token: a token fetched from `http://localhost:${KEYCLOAK_PORT}` names that issuer and
  is accepted by `query-api` inside the network (keys from `http://keycloak:8080`); `WalkthroughIT`
  checks it on every CI run.
- Compose changes made: restart persistence (Kafka log directory and Keycloak's data on named
  volumes; Apicurio Registry on SQL storage in PostgreSQL, its own `registry` role and schema) and
  `compose.e2e.yaml`, which switches the mock's generator off for the end-to-end suite. Existing dev
  volumes need one `docker compose down -v`.

## Deferred

| Decision | Why it can wait |
| --- | --- |
| Debezium as the relay; more than one relay instance | Production concern. The outbox table and AD-4 stay the same; only the relay changes. |
| Running more than one instance of `ingestion-service` (scheduler and relay leadership) | This build runs one instance. Needs a lock or leader election before scaling out. |
| Polling intervals, backoff, and scheduling at large customer counts | Tuning inside ingestion; calls grow with customers times sources. |
| How re-categorisation is triggered after a ruleset change | Internal to the categoriser; AD-6 and AD-7 fix how its output is applied. It will need the ingested topic retained long enough to replay. |
| Redrive of dead-letter topics | Operational tooling; AD-6 limits what can land there. |
| Publishing override events | No consumer exists. If one appears, query-api adopts AD-4. |
| Source corrections to a past transaction | AD-3 makes canonical transactions immutable; a correction model is production work. |
| Fraud or rules engine | Non-goal. It is the next consumer of `txagg.transaction.categorised.v1`. |
| Per-customer merchant rules | Non-goal. Slot reserved in AD-7. |
| Overall sync status when sources end differently | Decided 2026-11-16 in `epics.md`, Epic 6: in progress, complete, partial or failed. |
| Persistence library per service (JPA or JDBC) | Decided 2026-11-16 in `epics.md`: Spring `JdbcClient` in every service. |
| Search technique for transaction search | Decided 2026-11-16 in `epics.md`, Epic 5: `ILIKE` scoped to the customer; a trigram index is the production path. |
| Topic partition counts and retention | Partitions decided 2026-11-16 in `epics.md`: 3 by default, configurable. Retention remains deployment tuning. |
| OTLP backend image for compose | Decided 2026-11-16 in `epics.md`: `grafana/otel-lgtm` 0.41.0. |
| Versioned JSON events | Fallback only if Avro with the registry proves unworkable; SPIKE-01 showed it works. |
| Terraform, retention jobs, erasure and export endpoints, field-level encryption | Non-goals of the spec; named as production work in the docs. |
