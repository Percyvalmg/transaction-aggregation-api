---
status: final
stepsCompleted: [1, 2, 3, 4]
inputDocuments:
  - _bmad-output/specs/spec-transaction-aggregation-api/SPEC.md
  - _bmad-output/specs/spec-transaction-aggregation-api/stack.md
  - _bmad-output/specs/spec-transaction-aggregation-api/category-taxonomy.md
  - _bmad-output/specs/spec-transaction-aggregation-api/architecture-diagrams.md
  - _bmad-output/planning-artifacts/architecture/architecture-transaction-aggregation-api-2026-11-16/ARCHITECTURE-SPINE.md
  - _bmad-output/planning-artifacts/architecture/architecture-transaction-aggregation-api-2026-11-16/SPIKE-01-stack-validation.md
  - _bmad-output/planning-artifacts/architecture/architecture-transaction-aggregation-api-2026-11-16/SPIKE-02-open-questions.md
  - docs/brief.md
  - docs/c4/context.md
  - docs/c4/container.md
  - docs/adr/README.md
  - docs/adr/0001-three-services-sharing-only-events.md
  - docs/adr/0002-one-schema-per-service-query-api-is-the-only-writer-of-the-read-model.md
  - docs/adr/0003-the-sync-api-lives-in-ingestion-service.md
  - docs/adr/0004-one-mock-application-for-the-four-sources.md
  - docs/adr/0005-transactional-outbox-with-a-polling-relay.md
  - docs/adr/0006-deduplication-event-key-and-idempotent-consumers.md
  - docs/adr/0007-resilience4j-for-source-adapter-resilience.md
  - docs/adr/0008-avro-events-with-apicurio-registry.md
  - docs/adr/0009-the-taxonomy-is-a-file-copied-into-each-service-by-migration.md
  - docs/adr/0010-ingestion-is-scoped-to-one-source-and-one-customer.md
  - docs/adr/0011-hexagonal-structure-inside-each-service.md
  - docs/adr/0012-transactions-are-visible-before-they-are-categorised.md
  - docs/adr/0013-api-version-in-a-request-header.md
---

# transaction-aggregation-api - Epic Breakdown

## Overview

This document provides the complete epic and story breakdown for transaction-aggregation-api, decomposing the requirements from the spec (which stands in for a PRD) and the architecture spine into implementable stories. There is no UX design: the product is an API with no UI.

Each functional requirement names the spec capability (`CAP-n`) it comes from. The spec's capability success criteria remain the acceptance authority.

## Requirements Inventory

### Functional Requirements

**Mock sources (CAP-1)**

FR1: `mock-sources` serves four mock transaction sources (`CARD`, `EFT`, `CASH_VOUCHER`, `POS`), each with a payload shape and a pagination scheme distinct from the other three, as fixed by its OpenAPI description in `contracts`.
FR2: Each mock source returns a customer's records in arrival order and issues transaction ids unique across all customers of that source.
FR3: `mock-sources` exposes an admin endpoint that injects latency and failures per source, so tests can make one source slow, hung or failing while the others stay healthy.

**Ingestion (CAP-2, CAP-3, CAP-4, CAP-5)**

FR4: The system ingests from each source independently: with one source failing or hanging, transactions from the remaining sources continue to be ingested and served.
FR5: A source that was failing resumes ingestion without manual intervention once it is healthy again.
FR6: Each source record is normalised into one canonical transaction (`transactionId`, `customerId`, `source`, `sourceTxnId`, `amount`, `currency`, `direction`, `transactedAt`, `description`, `mcc`, `maskedCardRef`), with timestamps converted to UTC and direction expressed as `CREDIT` or `DEBIT`.
FR7: Ingestion is deduplicated and idempotent: re-ingesting the same source data any number of times leaves exactly one canonical transaction per `(source, sourceTxnId)`, with an id that never changes.
FR8: Ingestion runs by scheduled polling for every registered customer and every source, from a per-`(source, customer)` cursor that follows arrival order, so new and late-arriving source transactions appear without any request being made.
FR9: A customer can request an on-demand sync of their own data: `POST /syncs` returns `202` with `Location: /syncs/{id}` immediately, runs the same ingestion path as scheduled polling, and makes new transactions appear ahead of the next scheduled poll.
FR10: A customer can follow a sync: `GET /syncs/{id}` reports an overall status and a status per source (`IN_PROGRESS`, `DONE`, `FAILED`). "Complete" means ingested and published, not necessarily categorised.
FR11: At most one sync is in flight per customer: a sync request made while one is running returns that same sync.
FR12: A sync request inside the per-customer cooldown after the last completion (default 60 seconds, configurable) is refused with `429` and `Retry-After`.
FR13: Stored transactions and published `transaction.ingested` events cannot drift apart: with the broker unavailable during ingestion, or the service killed between store and publish, every stored transaction is published once the system recovers, and no event exists for a transaction that was not stored.

**Categorisation (CAP-6)**

FR14: The categoriser consumes each ingested transaction, assigns it a category from the fixed two-level taxonomy, and publishes a `transaction.categorised` event carrying the category code, the strategy that matched and the ruleset version.
FR15: A card transaction is categorised by its merchant category code (MCC) mapping; a transaction from any other source is categorised by keyword rules.
FR16: A transaction that no rule matches is categorised as `UNCATEGORISED`; the categoriser never emits an empty category.
FR17: Categorisation strategies form an ordered chain in which the first match wins; a new strategy can be registered without modifying existing strategies or the pipeline.
FR18: A transaction becomes visible to its customer as soon as it is ingested, with the status awaiting categorisation and no category; it gains its category when the categorised event arrives; it is never shown as "Uncategorised" while awaiting; the outcome is the same whichever of the two events arrives first.

**Customer override (CAP-7)**

FR19: A customer can override the category of a single transaction of their own, including one awaiting categorisation; an override naming a category outside the taxonomy is refused.
FR20: An override wins over rule-based categorisation: the transaction and every aggregate that includes it reflect the chosen category, and neither a later categorisation result nor re-categorisation reverts it.

**Transaction retrieval (CAP-8)**

FR21: A customer can list their transactions with keyset pagination (`cursor`, `limit`) in a stable order: `transactedAt` then `id`, both descending.
FR22: A customer can filter their transactions by date range, category, category group, source, direction, categorisation status and amount range, in any combination; filtered requests return exactly the matching transactions.
FR23: A customer can search their transactions by text; searched requests return exactly the matching transactions.
FR40: A customer can retrieve a single transaction of their own by id.
FR24: Each returned transaction shows its category and category group by display name and code, its categorisation status, its source, a decimal-string amount with currency and direction, and its time with the business-zone offset.

**Aggregates (CAP-9)**

FR25: A customer can retrieve spend by category and by category group.
FR26: A customer can retrieve spend by period, at a granularity of day, week or month chosen by the caller.
FR27: A customer can retrieve spend by source.
FR28: A customer can retrieve cash flow per period (day, week or month): inflow, outflow and net, counting every transaction whatever its status or category.
FR29: Spend totals count debits that are categorised or overridden; transfers are absent from spend; amounts awaiting categorisation are reported as a separate figure and in no category or group total; every aggregate is reported per currency with no conversion.
FR30: Aggregates use the Africa/Johannesburg business date (zone configurable): a transaction at 01:00 Johannesburg time counts toward that Johannesburg date, and a transaction arriving late for a past day changes that day's totals on the next read.

**Security (CAP-10)**

FR31: Every public endpoint of both public services rejects a request without a valid token with `401`.
FR32: A customer can read or modify only their own transactions, aggregates, overrides and syncs; the customer id comes only from the token's `customer_id` claim, and a resource belonging to another customer is answered with `404`.

FR41: A customer can retrieve the taxonomy (groups and categories with codes and display names), so a client can choose a valid category for an override.

**API conventions (Constraints)**

FR33: The API version is carried in the `API-Version` request header; a request without it gets version 1; an unsupported version is refused with `400`; paths carry no version.

**Observability (CAP-11)**

FR34: One transaction can be followed by a single trace from source fetch through the outbox, publication and categorisation to the read model.
FR35: Each service exposes liveness and readiness health endpoints; readiness reflects the state of its database and Kafka.
FR36: Metrics expose per-source ingestion outcomes, tagged by source.
FR37: Logs are structured JSON.

**Reviewer experience (CAP-12)**

FR38: `docker compose up` on a clean machine with Docker builds and starts the full system: PostgreSQL, Kafka, schema registry, Keycloak with the demo realm, an OTLP backend, `mock-sources` and the three services.
FR39: The README gives the build, run and test commands and a reviewer walkthrough (obtain a token from the local Keycloak, call the API); the walkthrough returns transactions from all four sources that are categorised or, briefly, awaiting categorisation, and the build and test commands pass.

### NonFunctional Requirements

NFR1: Production-grade: the submission is the only evidence of skill level and must read as real-world work, not a demo.
NFR2: Money is `BigDecimal` plus an ISO 4217 currency code, `ZAR` by default; no floating point anywhere (`numeric(19,4)` in PostgreSQL, Avro `decimal(19,4)`, a decimal string in JSON).
NFR3: Timestamps are stored in UTC and presented in Africa/Johannesburg; code takes the time from an injected `Clock`.
NFR4: No secrets in the repository; configuration comes from environment variables documented in `.env.example`.
NFR5: No personal data in logs, span attributes or metric tags: only transaction, customer, sync and event ids, source and category codes. Never descriptions, names, account numbers or card references.
NFR6: No full card number in any payload, table, event, log or response; the only card field is `maskedCardRef` (`****1234`). All data is synthetic.
NFR7: The system runs entirely locally; nothing depends on a cloud account. One multi-stage Dockerfile builds and runs the project.
NFR8: Failure isolation between services: with the categoriser stopped, new transactions still appear as awaiting categorisation; with one source stopped, the others keep flowing.
NFR9: Source adapter resilience: each adapter has its own circuit breaker, bulkhead and client timeouts, isolated from the others; retries only where the call is safe to repeat.
NFR10: Messaging durability: `acks=all` and the idempotent producer in every environment; replication factor 3 and `min.insync.replicas` 2 are the documented production settings (compose runs one broker). Delivery is at-least-once and every consumer is idempotent.
NFR11: Errors are RFC 9457 problem details (`application/problem+json`), including `401` and `403`.
NFR12: The data model is customer-agnostic: no branching on customer type, and no schema, event or rule carries a customer type or segment.
NFR13: Test coverage spans unit tests, integration tests on Testcontainers, contract tests between adapters and the mock sources, API tests, and one end-to-end suite across the services.
NFR14: Documentation: C4-style diagrams, ADRs for key decisions, one OpenAPI description per public service, a README covering build, run and test, and a data-protection section (synthetic data; POPIA in production; data minimisation; policy-driven retention, financial records typically five years; encryption in transit and at rest on the AWS target; access limited to the owning customer).
NFR15: The design documentation names the next extensions without building them: a fraud or rules engine as the next consumer of the categorised stream; per-customer merchant rules slotted ahead of the global rules; the AWS target (MSK, RDS, ECS, load balancer routing by path).
NFR16: CI on GitHub Actions runs build, test and image build.
NFR17: The stack is pinned by `stack.md` (which also names the local OTLP backend and `JdbcClient` for data access): Java 25, Spring Boot 4.1.2, Maven 3.9.16 wrapper, PostgreSQL 18.7, Kafka 4.2.2 (KRaft), Avro 1.12.2, Apicurio Registry 3.3.4, Resilience4j 2.4.0, Keycloak 26.8.2, springdoc-openapi 3.2.0, ArchUnit 1.5.1, Testcontainers 2.0.5.
NFR18: Schedule: build 2026-11-17 to 2026-11-27; submit by 2026-11-28; hard deadline 2026-12-01. Delivered as a GitHub link by email.

### Additional Requirements

**Starter template**

- None. The project is greenfield: a hand-built Maven reactor fixed by the spine's source tree. Epic 1 Story 1 is therefore the `platform` unit (AD-15), not a starter clone.

**Platform and shared bootstrap (AD-1, AD-15)**

- One Maven reactor with modules `contracts`, `mock-sources`, `ingestion-service`, `categoriser-service`, `query-api`, `e2e-tests`. A service module depends on `contracts` and on no other service module, in any scope.
- `contracts` holds only: Avro schemas, topic-name constants, the shared Kafka client properties file, the taxonomy file, the four source OpenAPI descriptions, and the demo customer fixture.
- The `platform` unit alone owns: reactor `pom.xml`, root `Dockerfile` (multi-stage, `MODULE` build argument), `compose.yaml`, `.env.example`, the CI workflow, one PostgreSQL init script under `infra/postgres` (used by compose and every integration test), and one Keycloak realm file under `infra/keycloak`.
- Keycloak realm `txagg`: audience mapper (`txagg-api`), `customer_id` user-attribute mapper, a user-profile component with `unmanagedAttributePolicy=ENABLED`, synthetic demo users. Started with `start-dev --import-realm`; `KC_HOSTNAME` fixed to the address clients use.
- Registry compatibility is set with `APICURIO_RULES_GLOBAL_COMPATIBILITY=BACKWARD` on the container, in compose and in integration tests.
- Broker topic auto-creation is off. Topics are declared by their sole producer and dead-letter topics by their consumer.
- Demo customer ids exist once, in the `contracts` fixture; realm users, the ingestion customer registry seed and the mock data all use them, and an `e2e-tests` check fails when they differ. The same suite asserts that demo transactions land in several categories.
- Compose: the PostgreSQL volume mounts at `/var/lib/postgresql`; `query-api` and `ingestion-service` publish separate host ports; one instance of each service.
- The first platform story settles the spine's three open questions, each with its fallback: compose behaviour (volume path, start-up order, host-issued token accepted in-network); contract tests running against the packaged `mock-sources` image within the build order; the relay span linking to the ingest trace in the OTLP backend.

**Data ownership (AD-2)**

- One PostgreSQL instance; one schema and one role per service (`ingestion`, `categoriser`, `query`); no privilege on other schemas or `public`; no cross-schema SQL, foreign key or view. Each service runs its own Flyway migrations with its own history table (`currentSchema` in the JDBC URL, `spring.flyway.schemas` and `default-schema` set).
- `ingestion` owns canonical transaction, outbox, source cursor, sync job, customer registry. `categoriser` owns taxonomy copy, MCC map, keyword rules, ruleset version. `query` owns the read model, override state, daily rollups, taxonomy copy.

**Ingestion (AD-3, AD-4, AD-11, AD-12)**

- The only ingestion unit of work is "fetch one source for one customer from its cursor"; scheduled polling and on-demand sync both call that one use case.
- A unit claims its cursor row with a lease (`locked_until`, set by one conditional `UPDATE`, extended with each page, cleared at the end, expiring after a crash); a unit whose claim fails does not run. Cursors are opaque, follow arrival sequence and only move forward.
- For each fetched page, the transaction rows, their outbox rows and the cursor advance commit in one local transaction. Insert uses `ON CONFLICT DO NOTHING` on `(source, source_txn_id)`. A canonical transaction is immutable after insert.
- Only the outbox relay calls Kafka: lock a batch with `FOR UPDATE SKIP LOCKED` ordered by id, send, wait for every acknowledgement, mark published, all in one transaction. One relay instance per service.
- One in-flight sync per customer is enforced by a unique partial index, not application locking. A source whose unit is already running is reported `IN_PROGRESS` while the sync retries the claim, then runs its own unit. A sync is complete only when its outbox rows are published.
- One `TransactionSource` port; one adapter per source in its own package under `adapter.out.source`, with its own HTTP client, timeouts, named circuit breaker and bulkhead. Resilience annotations only on `adapter.out` classes; retries only on the idempotent page fetch. Sources are polled on independent executions.
- The four source OpenAPI descriptions are written before the mock or the adapters. Each adapter's contract test runs against the packaged `mock-sources` image, never a stub.

**Events and consumers (AD-5, AD-6)**

- Topics `txagg.transaction.ingested.v1` (producer: ingestion; groups `txagg.categoriser`, `txagg.query`) and `txagg.transaction.categorised.v1` (producer: categoriser; group `txagg.query`); dead-letter topics `<topic>.<group>.dlt`.
- Record key is the customer id as a lower-case UUID string. Values are Avro specific records registered as `<topic>-value`. Both events embed the shared `CanonicalTransaction` record plus `eventId` and `occurredAt`; the categorised event adds `categoryCode`, `strategyId`, `rulesetVersion`. Events carry category codes, never names.
- Every service imports the Kafka client properties file from `contracts` and overrides none of its keys.
- Query-api projection rules: ingested with row absent inserts `PENDING`, with row present changes nothing; categorised with row absent inserts `CATEGORISED`, with row present is ignored if `OVERRIDDEN`, otherwise applied only when its `rulesetVersion` is greater than or equal to the stored one.
- The categoriser keeps no per-transaction state and uses no outbox: it commits the consumed offset only after the produce is acknowledged.
- Only events that cannot be deserialised or fail validation go to the dead-letter topic. Infrastructure failures are retried with backoff without limit.

**Category state, taxonomy and rollups (AD-7, AD-8, AD-9)**

- `categorisationStatus` is `PENDING`, `CATEGORISED` or `OVERRIDDEN`; query-api alone owns the category a customer sees.
- The taxonomy file in `contracts` holds group code, category code, display names and `excludedFromSpend` (only `TRANSFERS`). `categoriser-service` and `query-api` each seed their own table by migration, and each has a test that fails when its table differs from the file.
- `rulesetVersion` is an integer raised by migration whenever the MCC map or keyword rules change.
- Daily rollups are keyed by `(customer_id, business_date, currency, source, direction, category_code)` with a distinct pending marker. Every read-model transition locks the row, computes the rollup change from before and after state, and applies both in one database transaction. Aggregate endpoints read rollups only. One function converts `transactedAt` to the business date (`txagg.business-zone`).

**Security (AD-10)**

- Both public services are OAuth2 resource servers with the same three properties: `jwk-set-uri` (in-network Keycloak), `issuer-uri` (the outside address, compared as a string) and `audiences=txagg-api`.
- Each public service supplies the same authentication entry point and access-denied handler so that `401` and `403` carry RFC 9457 bodies (Spring Security's default `401` has no body).

**Structure and API conventions (AD-13, Consistency Conventions)**

- Hexagonal packages under `com.percyvalmasuku.txagg.<service>`: `domain`, `application`, `adapter.in.{rest,kafka,scheduler}`, `adapter.out.{source,persistence,messaging}`, `config`. Query-api read endpoints may call a query class in `adapter.out.persistence` directly; its writes go through `application`. An ArchUnit test in each service fails the build on a violation.
- API versioning uses Spring Framework's built-in support (`spring.mvc.apiversion.use.header=API-Version`, `spring.mvc.apiversion.default=1`); one live version per endpoint.
- Naming, ids, money, time and config conventions as in the spine's Consistency Conventions table.
- `docs/openapi`: one committed description per public service, generated by springdoc and checked by a test.
- Test naming: unit classes end in `Test` (no container); integration classes end in `IT` (Testcontainers with the compose images and the shared init script). API tests run over HTTP with signed test tokens and cover `401`, tenancy and versioning.
- Build order, used by CI and the README alike: package and unit tests, then images, then integration, contract and API tests, then end to end.

**Observability (AD-14)**

- All services export OpenTelemetry traces and metrics over OTLP. The ingest span's `traceparent` is stored in a column on the outbox row and set as a record header by the relay; listeners run with observation enabled.
- Kafka readiness is a health indicator each service supplies; Spring Boot provides none.

**Build facts from the spikes**

- Every service and test JVM sets `org.apache.avro.SERIALIZABLE_PACKAGES` to the Avro namespace.
- Dependencies beyond the Boot starters: `flyway-database-postgresql` and `spring-boot-starter-aspectj` (required by Resilience4j annotations).
- Resilience4j annotations work through a proxy: they apply only to calls from another bean, and state must be read through a method.
- Testcontainers 2 module and package names changed (`testcontainers-postgresql`, `org.testcontainers.postgresql`).
- Not yet proven and to be confirmed by the story that first needs it: ArchUnit reading Java 25 classes; a `403` problem body; OTLP export to a backend.

**Decisions deferred by the spine to story design**

- Overall sync status when sources end differently: decided on 2026-11-16, see Epic 6.
- Persistence library per service: decided on 2026-11-16 as plain JDBC (`JdbcClient`) in every service.
- Search technique for transaction search: decided on 2026-11-16 as `ILIKE`, see Epic 5.
- OTLP backend image for compose: decided on 2026-11-16 as `grafana/otel-lgtm` 0.41.0, the tag current on Docker Hub that day.
- Topic partition counts: decided on 2026-11-16 as 3 by default, configurable. Retention stays deployment tuning.
- Polling interval: decided on 2026-11-16 as 30 seconds by default, configurable. Backoff stays tuning inside ingestion.

**Gaps in the spec, resolved with the product owner on 2026-11-16**

- Filter set for the transaction list: date range, category, category group, source, direction, categorisation status, amount range (FR22).
- A single transaction can be fetched by id (FR40).
- The taxonomy is readable through the API (FR41).
- Period granularity for spend by period and cash flow is day, week or month, derived from the daily rollups (FR26, FR28).
- FR40 and FR41 were added after the first numbering and sit with their feature areas, out of numeric order.

### UX Design Requirements

Not applicable. The product has no UI (spec non-goal).

### FR Coverage Map

FR1: Epic 2 - Four mock sources with distinct shapes and pagination (CARD mock is built in Epic 1)
FR2: Epic 2 - Arrival order and source-unique transaction ids
FR3: Epic 2 - Latency and failure injection per source
FR4: Epic 2 - Independent ingestion per source
FR5: Epic 2 - Automatic recovery of a failed source
FR6: Epic 1 - Canonical transaction normalisation
FR7: Epic 1 - Deduplicated, idempotent ingestion
FR8: Epic 1 - Scheduled polling from a per-source, per-customer cursor
FR9: Epic 6 - `POST /syncs`
FR10: Epic 6 - `GET /syncs/{id}` with per-source status
FR11: Epic 6 - One in-flight sync per customer
FR12: Epic 6 - Sync cooldown
FR13: Epic 1 - Transactional outbox and relay
FR14: Epic 3 - Categoriser consumes ingested, publishes categorised
FR15: Epic 3 - MCC mapping and keyword rules
FR16: Epic 3 - Uncategorised fallback
FR17: Epic 3 - Pluggable strategy chain
FR18: Epic 3 - Awaiting categorisation, then categorised, in either event order (the awaiting status is first shown in Epic 1)
FR19: Epic 5 - Category override on one transaction
FR20: Epic 5 - Override wins over rules and reaches aggregates
FR21: Epic 1 - Transaction list with keyset pagination
FR22: Epic 5 - Transaction filters
FR23: Epic 5 - Transaction search
FR24: Epic 1 - Transaction response shape (category fields filled from Epic 3)
FR25: Epic 4 - Spend by category and group
FR26: Epic 4 - Spend by period
FR27: Epic 4 - Spend by source
FR28: Epic 4 - Cash flow
FR29: Epic 4 - Spend, pending and per-currency totals rules
FR30: Epic 4 - Business date and late data
FR31: Epic 1 - `401` without a valid token
FR32: Epic 1 - Tenancy by token claim
FR33: Epic 1 - `API-Version` header
FR34: Epic 7 - One trace across the pipeline
FR35: Epic 1 - Liveness and readiness
FR36: Epic 2 - Per-source ingestion metrics
FR37: Epic 1 - Structured JSON logs
FR38: Epic 1 - `docker compose up` starts the full system
FR39: Epic 7 - README walkthrough, build and test commands
FR40: Epic 5 - Single transaction by id
FR41: Epic 3 - Taxonomy read endpoint

## Epic List

Seven epics. Each is a vertical slice that a customer or reviewer can use, built on earlier epics only.

| Epic | Needs | Budget (days) | Done by end of |
| --- | --- | --- | --- |
| 1 | none | 3 | 2026-11-19 |
| 2 | 1 | 1.5 | 2026-11-21 (midday) |
| 3 | 1, 2 | 1.5 | 2026-11-22 |
| 4 | 3 | 1.5 | 2026-11-24 |
| 5 | 4 (override only; filter, search and get-by-id need only 3) | 1 | 2026-11-25 |
| 6 | 2 | 1 | 2026-11-26 |
| 7 | all | 1.5 | 2026-11-27 |

The dates count all eleven days from 2026-11-17 to 2026-11-27, including the weekend of 21 and 22 November.

The submission line is Epics 1 to 4 plus Story 7.3: that much must ship. If Epic 4 is not done by the end of 2026-11-24, the trims below are taken in order without further discussion.

After Epic 1, two lanes may run side by side, since they touch different modules: lane A is Stories 2.1 to 2.5 (`mock-sources`, `ingestion-service`); lane B is Stories 3.1 to 3.3 (`query-api` taxonomy, `categoriser-service`). They join at Stories 3.4 and 3.5. The epic order is unchanged; the lanes are allowed, not required.

Rules that hold across epics:

- Story 1.1 is a skeleton that starts under `docker compose up` and passes CI. Checkpoint at the end of 2026-11-18: if compose is not green, take the spine's fallbacks and move on.
- Epic 1 writes all four source API descriptions, and the `TransactionSource` port and cursor are designed against all four, although only the card source is built there.
- The query-api projection goes through one "apply transition" use case from Epic 1, so Epic 4 adds the rollup change in one place.
- The `e2e-tests` module starts in Epic 1. Every epic closes with an end-to-end check of its outcome, its README section, and regenerated OpenAPI descriptions.
- NFRs (no personal data in logs, no floating point, layering tests, the test layers) are met inside each epic, not deferred to Epic 7.
- Each story has a `Covers` line naming the requirements (FR, NFR) and architecture decisions (AD) it implements. The spine is the authority for an AD's full text.
- Every integration test uses the compose images and the shared PostgreSQL init script, and starts the registry with the global `BACKWARD` rule.
- `e2e-tests` runs under a Maven profile `e2e` against a stack that is already running, addressed through environment variables. It shells out to `docker compose stop` and `start` for outage tests. CI runs `docker compose up -d --wait` before it, with a `compose.e2e.yaml` override that switches the mock's background generator off so the suite is deterministic. The stack a reviewer starts from the README keeps the generator on.
- If the schedule slips, trim in this order: transaction search (Story 5.3); Epic 6; the additional ADRs of Story 7.2; the `week` granularity; the amount and group filters; the mock's background generator (its emit endpoint stays).

### Epic 1: Card transactions reach an authenticated API
A reviewer runs `docker compose up`, obtains a token from the local Keycloak, and lists their own card transactions, shown as awaiting categorisation. The pipeline spine is live end to end: platform and contracts, the card mock and its adapter, scheduled idempotent ingestion, the outbox and relay, the read model, authentication, tenancy, versioning, problem-details errors, health, JSON logs and CI.
**FRs covered:** FR6, FR7, FR8, FR13, FR21, FR24, FR31, FR32, FR33, FR35, FR37, FR38

### Epic 2: All four sources, isolated from each other
A customer sees transactions from card, EFT, cash voucher and point of sale. A failing or hung source does not stop the others and recovers on its own; an operator sees ingestion outcomes per source.
**FRs covered:** FR1, FR2, FR3, FR4, FR5, FR36

### Epic 3: Transactions are categorised
A customer sees each transaction gain a category from the fixed taxonomy shortly after it appears, and can read the taxonomy. With the categoriser stopped, new transactions still appear as awaiting categorisation.
**FRs covered:** FR14, FR15, FR16, FR17, FR18, FR41

### Epic 4: Aggregates
A customer retrieves spend by category and group, by period and by source, and cash flow, with amounts awaiting categorisation shown separately and days defined by the Johannesburg business date.
**FRs covered:** FR25, FR26, FR27, FR28, FR29, FR30

### Epic 5: Find and correct transactions
A customer filters and searches their transactions, fetches one by id, and overrides a category; the override wins everywhere, including in aggregates.
**FRs covered:** FR19, FR20, FR22, FR23, FR40

### Epic 6: On-demand sync
A customer requests a sync of their own data and follows its progress per source, with one sync in flight at a time and a cooldown between syncs.
**FRs covered:** FR9, FR10, FR11, FR12

### Epic 7: Traceable and submission-ready
An operator follows one transaction through a single trace across the pipeline. A reviewer on a clean machine follows the README from clone to categorised transactions and correct aggregates, and finds the data-protection section, the AWS target and the named next extensions in the docs.
**FRs covered:** FR34, FR39

## Epic 1: Card transactions reach an authenticated API

A reviewer runs `docker compose up`, obtains a token from the local Keycloak, and lists their own card transactions, shown as awaiting categorisation. The pipeline spine is live end to end.

Decisions for this epic and the ones after it:

- Persistence is plain JDBC (Spring `JdbcClient`) in every service; no JPA. The work is SQL-first: `ON CONFLICT`, `FOR UPDATE SKIP LOCKED`, conditional upserts and rollup changes.
- Circuit breakers, bulkheads and retries are added to all four adapters together in Epic 2. The card adapter has timeouts only in this epic.
- `ingestion-service` becomes a resource server in Epic 6, with its first public endpoint.
- The categorised event schema is added in Epic 3.
- There are three demo customers. They are seeded into the ingestion customer registry only under the `demo` Spring profile, which compose activates; the core migrations hold no demo data.
- Topics are declared with `txagg.kafka.partitions` partitions (3 by default), so keying by customer is exercised, and replication factor 1 locally.
- Unauthenticated access is limited to the liveness and readiness endpoints and, on the two public services, the API description and Swagger UI. Every other endpoint needs a token.
- Defaults, each a `txagg.*` property: list `limit` 50 with a maximum of 200; poll interval 30 seconds; relay interval 1 second with a batch of 100.
- Problem details use `type` `urn:txagg:problem:<code>`. The codes are listed once, in `docs/problem-types.md`. Each public service defines its own constants and its own authentication entry point and access-denied handler; that duplication is intended, because services share no code (AD-1). `detail` never repeats a value the caller sent.
- The realm has a public client with direct access grants so the README can obtain a token with one `curl` call; it is documented as a demonstration set-up. API tests do not use Keycloak: they sign tokens with a test key pair and point the decoder at a test key set.

### Story 1.1: System starts with one command

As a reviewer,
I want `docker compose up` to build and start the whole system in a healthy state,
So that I can run the submission without any set-up beyond Docker.

**Covers:** FR35, FR37, FR38; NFR2, NFR3, NFR4, NFR7, NFR16, NFR17; AD-1, AD-2, AD-13, AD-14, AD-15

**Acceptance Criteria:**

**Given** a clean clone on a machine with Docker and no JDK
**When** I run `docker compose up`
**Then** PostgreSQL 18.7, Kafka 4.2.2 (KRaft, one broker), Apicurio Registry 3.3.4, Keycloak 26.8.2, an OTLP backend (`grafana/otel-lgtm` 0.41.0), `mock-sources`, `ingestion-service`, `categoriser-service` and `query-api` start and report healthy
**And** the four applications are built by one multi-stage `Dockerfile` at the repository root, selected with the `MODULE` build argument
**And** the reactor is compiled once, in one shared build stage with a BuildKit cache mount for the Maven repository, and the four runtime images copy from it, so the first start does not compile four times
**And** each JVM container has a memory limit and a `MaxRAMPercentage` setting
**And** `query-api` and `ingestion-service` are published on separate host ports
**And** Keycloak starts healthy with no realm; the realm import is added in Story 1.7

**Given** the repository
**When** I inspect its layout
**Then** one Maven reactor with the wrapper (Maven 3.9.16, Java 25, Spring Boot 4.1.2) holds the modules `contracts`, `mock-sources`, `ingestion-service`, `categoriser-service`, `query-api` and `e2e-tests`
**And** each service module depends on `contracts` and on no other service module
**And** versions match the Stack table of the architecture spine

**Given** the PostgreSQL container starts on an empty volume mounted at `/var/lib/postgresql`
**When** the init script under `infra/postgres` has run
**Then** the roles and schemas `ingestion`, `categoriser` and `query` exist, each role owns its schema, and no role has any privilege on another schema or on `public`
**And** each service connects as its own role with its schema as the current schema, and Flyway is configured with that schema and its own history table

**Given** the compose stack is running
**When** I query the registry's admin rules and the broker's configuration
**Then** the registry lists a global `COMPATIBILITY` rule set to `BACKWARD`
**And** broker topic auto-creation is off

**Given** a running service
**When** I call its Actuator liveness and readiness endpoints
**Then** liveness reports up, and readiness reflects the service's database and Kafka, using a Kafka health indicator the service supplies
**And** with Kafka stopped, readiness reports down while liveness stays up
**And** compose start-up order uses these health checks
**And** liveness and readiness are the only Actuator endpoints exposed over HTTP

**Given** a running service
**When** it writes a log line
**Then** the line is structured JSON
**And** the service is configured to export traces and metrics over OTLP to the compose backend

**Given** each of the three services
**When** its tests run
**Then** an ArchUnit test enforces the dependency diagram of the spine (`domain` and `application` import nothing from Spring Web, Spring Kafka, JDBC or Resilience4j) and runs on Java 25 classes
**And** it forbids `float` and `double` in `domain` and `application`, so money is never floating point
**And** it forbids reading the system clock (`Instant.now()`, `LocalDate.now()` and the like without a `Clock` argument) outside `config`, so time comes from the injected `Clock`

**Given** a push to GitHub
**When** the Actions workflow runs
**Then** it executes the spine's build order (package and unit tests, then images, then integration, contract and API tests, then end to end) and passes
**And** a secret-scanning step (gitleaks) runs over the repository and passes, with an allowlist entry reserved for the synthetic demo users of the Keycloak realm file

**Given** the repository
**When** I search it for credentials
**Then** it contains none; `.env.example` documents every variable, and a README stub states the one command to start

**Given** the checkpoint at the end of 2026-11-18
**When** compose is not yet green
**Then** the spine's fallback is taken (adjust compose only) and the remaining problem is recorded as a known issue for Story 1.8

### Story 1.2: Source contracts and the card mock

As an engineer building a source adapter,
I want each source's API fixed by a contract, and a card mock that implements its contract,
So that adapters and mocks are built against the same definition and cannot drift.

**Covers:** FR1 and FR2 for the card source; NFR6; AD-1, AD-12, AD-15

**Acceptance Criteria:**

**Given** the `contracts` module
**When** I open the source API descriptions
**Then** there is one OpenAPI description for each of `CARD`, `EFT`, `CASH_VOUCHER` and `POS`
**And** each fixes the path, payload shape, pagination scheme, customer parameter, timestamp zone and how direction is expressed
**And** no two descriptions share a payload shape or a pagination scheme
**And** the descriptions follow this table:

| Source | Pagination | Amount and direction | Time |
| --- | --- | --- | --- |
| `CARD` | page number (`page`, `size`) | integer minor units; `type` of `PURCHASE` (debit) or `REFUND` (credit) | ISO 8601 in UTC |
| `EFT` | opaque token (`after` in the request, `next` in the body) | decimal string; `debitCreditIndicator` of `DR` or `CR` | local South African time with no offset |
| `CASH_VOUCHER` | sequence number (`sinceSeq`, `max`) | decimal number; `eventType` of `ISSUED` (debit) or `REDEEMED` (credit) | epoch milliseconds |
| `POS` | `Link` header with `rel="next"`, built on `startingAfter` | signed decimal, negative meaning money out | ISO 8601 with a `+02:00` offset |
**And** each states that records are returned in arrival order and that transaction ids are unique across all customers of that source

**Given** the `contracts` module
**When** I open the demo customer fixture
**Then** it lists three demo customer ids as lower-case UUIDs, and it is the only place those ids are defined

**Given** `mock-sources` is running
**When** I request the card endpoint for a demo customer
**Then** the response conforms to the `CARD` description, checked by a test against that description
**And** following its pagination to the end returns every record for that customer exactly once, in arrival order

**Given** the card mock data
**When** I inspect any payload
**Then** it contains no full card number, only a masked reference
**And** all data is synthetic, belongs to customers in the fixture, and carries merchant category codes that the taxonomy's illustrative signals cover across several categories

**Given** two demo customers
**When** I request the card endpoint for each
**Then** each receives only their own records, and no transaction id appears for both

**Given** a customer id that is not in the fixture
**When** I request the card endpoint
**Then** the response is empty and well-formed, as the description specifies

**Given** `mock-sources` is running
**When** I call its admin emit endpoint with a source, a customer and a count
**Then** that many new synthetic records are appended for that customer at the end of that source's arrival order, generated from a deterministic seed
**And** the endpoint can emit a record whose transaction time is in the past, to stand for a late arrival
**And** it works for every source the mock implements

**Given** the mock's background generator, on by default at a low rate and switched off by a property
**When** the mock runs with it on
**Then** new records keep arriving for the demo customers without any request, so a reviewer sees new transactions appear
**And** tests run with it off

### Story 1.3: Source records are stored once each, whatever the source

As a customer,
I want every source record stored as one canonical transaction, however often it is fetched,
So that my data is complete and free of duplicates.

**Covers:** FR6, FR7; NFR2, NFR5; AD-2, AD-3, AD-12

**Acceptance Criteria:**

**Given** the `ingestion` schema
**When** the service's migrations run
**Then** they create `customer_registry`, `source_cursor` keyed by `(source, customer_id)` with a nullable `locked_until` and rows inserted on first use, and `canonical_transaction` with a unique constraint on `(source, source_txn_id)`
**And** they create no other table
**And** under the `demo` Spring profile an additional Flyway location seeds `customer_registry` from the demo customer fixture; without the profile the registry is empty

**Given** the application layer
**When** I read the `TransactionSource` port
**Then** it fetches one page for one customer from an opaque string cursor and returns canonical candidates and the next cursor
**And** a note in the story's record shows how each of the four pagination schemes from Story 1.2 maps onto that cursor

**Given** four in-memory fake sources, one per pagination scheme of Story 1.2
**When** tests drive the "fetch one source for one customer from its cursor" use case with each
**Then** every fake's records are stored exactly once and the tests pass without any change to the port
**And** no real adapter and no HTTP call is involved in this story

**Given** a canonical candidate
**When** it is stored
**Then** the canonical transaction has a generated UUID, its `source`, the source's transaction id, a positive `amount` as `BigDecimal` in `numeric(19,4)`, `currency`, `direction` of `CREDIT` or `DEBIT`, `transactedAt` in UTC, `description`, and nullable `mcc` and `maskedCardRef`
**And** `mcc` is a four-character string that keeps its leading zeros

**Given** a page has been fetched
**When** it is stored
**Then** its transaction rows and the cursor advance commit in one local transaction
**And** a failure before commit leaves neither the rows nor the new cursor

**Given** the same source data is ingested three times
**When** I count canonical transactions
**Then** there is exactly one per `(source, source_txn_id)`, and each id is the one generated at first insert

**Given** a unit of work starts for a source and customer
**When** it claims the cursor
**Then** it inserts the cursor row if absent (`ON CONFLICT DO NOTHING`) and claims it with one conditional `UPDATE` that sets `locked_until` to now plus `txagg.ingestion.cursor-lease` (2 minutes by default) where `locked_until` is null or in the past, taking now from the injected `Clock`
**And** each page's transaction extends the lease, and the unit clears it when it ends, whether it succeeded or failed

**Given** a unit of work holds the lease on a cursor row
**When** a second unit starts for the same source and customer
**Then** its claim updates no row and the second unit does not run

**Given** a unit that died holding a lease
**When** the lease time has passed
**Then** the next unit claims the cursor and runs, with no manual step

**Given** a source that receives a new record whose transaction time is earlier than records already ingested
**When** the next unit runs
**Then** the record is ingested, because the cursor follows arrival order, and the cursor never moves backwards

**Given** a fetch that returns an empty page
**When** the unit of work ends
**Then** no row is written, the cursor is unchanged and the unit's outcome is success

**Given** a page containing a record that cannot be normalised (no transaction id, a zero amount, more than four decimal places, an unknown currency code, or an unreadable timestamp)
**When** the page is stored
**Then** that record is skipped and counted as rejected for its source, a log line records the source and the source's transaction id only, the other records of the page are stored, and the cursor advances past the page
**And** one bad record therefore never stalls a cursor

**Given** two sources that issue the same transaction id
**When** both records are ingested
**Then** two canonical transactions exist, because uniqueness is on `(source, source_txn_id)`

**Given** a fetch that fails
**When** the unit of work ends
**Then** the cursor is unchanged and no partial page is stored

**Given** any log line written during ingestion
**When** I read it
**Then** it carries only `transactionId`, `customerId` and `source`, never a description or card reference

### Story 1.4: Card transactions are collected on a schedule

As a customer,
I want my card transactions collected automatically,
So that my data arrives without my asking.

**Covers:** FR6, FR8; NFR9 (timeouts), NFR13; AD-3, AD-12

**Acceptance Criteria:**

**Given** the card adapter
**When** I read the code
**Then** it implements `TransactionSource` in its own package under `adapter.out.source`, with its own HTTP client and its own connect and response timeouts
**And** the port and the use case of Story 1.3 are unchanged

**Given** a card record
**When** the adapter maps it
**Then** the integer minor units become a decimal `amount`, `PURCHASE` becomes `DEBIT` and `REFUND` becomes `CREDIT`, the UTC timestamp becomes `transactedAt`, and the masked reference becomes `maskedCardRef` in the form `****1234`
**And** the page number and the position within the page are encoded in the opaque cursor

**Given** the card mock holds transactions for a registered customer
**When** the scheduler fires
**Then** the use case of Story 1.3 runs for every registered customer, and their card transactions are stored without any API request being made
**And** the interval is `txagg.ingestion.poll-interval`, 30 seconds by default
**And** the scheduler can be switched off by a property, for tests

**Given** the card mock receives records after a poll
**When** the next poll runs
**Then** only the new records are fetched and stored

**Given** the mock takes longer than the adapter's response timeout
**When** the adapter calls it
**Then** the call fails within the timeout and the cursor is unchanged

**Given** the packaged `mock-sources` image
**When** the card adapter's contract test runs in the build order
**Then** it passes against that image and not a stub
**And** if the image cannot be built within the same Maven run, the spine's fallback is used (build the image in a preceding step) and the result is recorded

### Story 1.5: Every stored transaction is published, and nothing else

As a downstream consumer of transaction events,
I want every stored transaction published exactly when it has been stored,
So that stored transactions and published events cannot drift apart.

**Covers:** FR13; NFR10; AD-4, AD-5, AD-14, AD-15

**Acceptance Criteria:**

**Given** the `contracts` module
**When** I open the event schemas
**Then** an Avro `CanonicalTransaction` record and a `TransactionIngested` event (with `eventId` and `occurredAt`) exist in the namespace `com.percyvalmasuku.txagg.contracts.events`, with `amount` as `decimal(19,4)` and times as `timestamp-millis`
**And** `contracts` also holds the topic-name constants and one shared Kafka client properties file (Apicurio serialisers, `acks=all`, idempotence, `auto.offset.reset=earliest`)
**And** every service and test JVM sets `org.apache.avro.SERIALIZABLE_PACKAGES` to that namespace

**Given** `ingestion-service` starts
**When** I list topics
**Then** `txagg.transaction.ingested.v1` exists, declared by `ingestion-service` with `txagg.kafka.partitions` partitions (3 by default)

**Given** a fetched page
**When** it is stored
**Then** one `outbox` row per newly inserted transaction is written in the same local transaction as the transaction rows and the cursor advance
**And** a record skipped as a duplicate produces no outbox row
**And** each outbox row stores the W3C `traceparent` of the ingest span

**Given** pending outbox rows
**When** the relay runs
**Then** it locks a batch with `FOR UPDATE SKIP LOCKED` ordered by id, sends each event keyed by the customer id as a lower-case UUID string with the stored `traceparent` as a record header, waits for every acknowledgement, and marks the rows published, all in one transaction
**And** the schema is registered as `txagg.transaction.ingested.v1-value`
**And** only the relay calls Kafka; no other class in the service produces

**Given** the broker is paused
**When** ingestion runs and then the relay runs
**Then** ingestion succeeds, the relay fails and rolls back, and the rows stay pending
**And** once the broker returns, every pending row is published

**Given** the service is killed after storing a page and before the relay runs
**When** it restarts
**Then** every stored transaction is published
**And** no event exists for a transaction that is not stored

**Given** the relay's send is acknowledged and the service is killed before the rows are marked
**When** it restarts
**Then** the events are sent again, which is the documented at-least-once behaviour

**Given** the outbox migration
**When** it runs
**Then** it adds only the `outbox` table to the `ingestion` schema

**Given** the relay
**When** it is idle or busy
**Then** it runs every `txagg.outbox.relay-interval` (1 second by default) over at most `txagg.outbox.batch-size` rows (100 by default)

**Given** the Kafka configuration of every service
**When** a test compares it with the shared properties file in `contracts`
**Then** no service overrides any key of that file

### Story 1.6: Ingested transactions appear in the read model

As a customer,
I want a transaction to be available to read as soon as it has been ingested,
So that I see my data without waiting for categorisation.

**Covers:** FR18 (awaiting status); NFR10, NFR13; AD-2, AD-6, AD-7, AD-9

**Acceptance Criteria:**

**Given** the `query` schema
**When** the service's migrations run
**Then** they create `read_transaction`, holding the canonical fields, a `business_date`, a nullable `category_code`, a `categorisation_status` and a `ruleset_version`, and no other table

**Given** a `TransactionIngested` event for a transaction that is not in the read model
**When** `query-api` consumes it in the consumer group `txagg.query`
**Then** a row is inserted with status `PENDING` and no category

**Given** a `TransactionIngested` event for a transaction that is already in the read model
**When** it is consumed again
**Then** the row is unchanged

**Given** the listener
**When** I trace its call path
**Then** every change to a read-model transaction goes through one application use case that locks the row and applies the transition from its state before to its state after in one database transaction, so later epics extend that one place

**Given** a record on the topic that cannot be deserialised or fails validation
**When** it is consumed
**Then** it is sent to `txagg.transaction.ingested.v1.txagg.query.dlt`, declared by `query-api`, and consumption continues

**Given** the database is unavailable
**When** an event is consumed
**Then** it is retried with backoff without limit, the partition is held, and nothing is sent to the dead-letter topic
**And** the event is applied once the database returns

**Given** an integration test (Testcontainers, compose images, shared init script) has published `TransactionIngested` events for a demo customer to the topic itself
**When** it waits for the projection
**Then** the read model holds exactly one row per ingested transaction, with amounts equal to the source amounts to four decimal places

**Given** a row is inserted into the read model
**When** its `business_date` is set
**Then** it is `transactedAt` converted in the zone `txagg.business-zone` (default `Africa/Johannesburg`) by one function in `query-api`
**And** no other code and no SQL computes a business date; later stories read the stored column
**And** a transaction at 23:30 UTC gets the following day as its business date under the default zone, 01:30 in Johannesburg

**Given** `query-api` starts before `txagg.transaction.ingested.v1` has been declared, with broker topic auto-creation off
**When** the topic is created later
**Then** the service has stayed live throughout and begins consuming without a restart

### Story 1.7: A customer lists their own transactions with a token

As a customer,
I want to list my transactions through an authenticated API,
So that I can read my data and nobody else can.

**Covers:** FR21, FR24, FR31, FR32, FR33; NFR11, NFR13, NFR14; AD-10, AD-13, AD-15

**Acceptance Criteria:**

**Given** the realm file under `infra/keycloak`
**When** Keycloak imports it
**Then** the realm `txagg` has a client with an audience mapper adding `txagg-api` and a user-attribute mapper adding `customer_id`, a user-profile component with `unmanagedAttributePolicy` `ENABLED`, one synthetic user per customer in the demo fixture, and a public client with direct access grants for the README's token call
**And** no real credential or key is committed

**Given** `query-api`
**When** I read its security configuration
**Then** it is an OAuth2 resource server with `jwk-set-uri` (Keycloak's in-network address), `issuer-uri` (the address a client outside compose sees) and `audiences=txagg-api`

**Given** a valid token for customer A
**When** I call `GET /transactions`
**Then** I receive only customer A's transactions, ordered by `transactedAt` then `id`, both descending
**And** the customer id is taken only from the `customer_id` claim; a customer id supplied in the query or body has no effect

**Given** more transactions than `limit`
**When** I follow the returned `cursor` to the end
**Then** every transaction is returned exactly once, in the same order, including when new transactions are ingested between pages
**And** transactions with an equal `transactedAt` are ordered by `id`
**And** the last page carries no cursor
**And** the cursor is an opaque string

**Given** a transaction in the response
**When** I read its fields
**Then** it has `id`, `source`, `amount` as a decimal string, `currency`, `direction`, `transactedAt` in ISO 8601 with the Africa/Johannesburg offset, `description`, `maskedCardRef`, and `categorisationStatus` `PENDING` with a null category and group
**And** JSON field names are camel case

**Given** a request with no token, an expired token, a token with the wrong audience, or a token without a `customer_id` claim
**When** I call any endpoint of `query-api` other than health, the API description and Swagger UI
**Then** the response is `401`, or `403` for the missing claim, with an `application/problem+json` body from the service's authentication entry point and access-denied handler

**Given** a request
**When** it has no `API-Version` header
**Then** it is served as version 1
**And** `API-Version: 1` gives the same result, and an unsupported version is refused with `400` as a problem-details body
**And** the path carries no version

**Given** no `limit`
**When** I call `GET /transactions`
**Then** at most 50 transactions are returned

**Given** a `limit` below 1 or above 200, or a malformed `cursor`
**When** I call `GET /transactions`
**Then** the response is `400` as a problem-details body

**Given** any problem-details body from `query-api`
**When** I read it
**Then** its `type` is `urn:txagg:problem:<code>` with a code listed in `docs/problem-types.md`, and its `detail` repeats no value the caller sent

**Given** `query-api` is running
**When** I open its Swagger UI without a token
**Then** I can browse every endpoint, and after entering a bearer token through its authorise control I can call them

**Given** the migration for this story
**When** it runs
**Then** it adds an index on `read_transaction` `(customer_id, transacted_at desc, id desc)` so the list is served by keyset, and nothing else

**Given** the API test suite
**When** it runs over HTTP with signed test tokens
**Then** it covers `401`, tenancy between two customers, versioning and pagination

**Given** `docs/openapi`
**When** the build runs
**Then** it holds the committed description for `query-api`, generated by springdoc, documenting the `API-Version` header and the bearer scheme, and a test fails when the committed file differs from the generated one

### Story 1.8: The reviewer walkthrough passes end to end

As a reviewer,
I want to follow the README from clone to my first authenticated API call,
So that I can see the system working within minutes.

**Covers:** FR38; NFR13; AD-10, AD-15

**Acceptance Criteria:**

**Given** the compose stack is running
**When** the `e2e-tests` suite obtains a token for a demo user from Keycloak through its host address and calls `GET /transactions` on `query-api`
**Then** the token is accepted inside the compose network
**And** the response lists that customer's card transactions with status `PENDING`

**Given** the compose stack has just started on an empty volume
**When** the suite waits without making any ingestion request
**Then** card transactions appear, having passed through the mock, ingestion, the outbox, Kafka and the read model

**Given** the demo customer fixture in `contracts`
**When** the suite compares it with the realm users' `customer_id` attributes, the ingestion customer registry and the customers in the mock data
**Then** all four hold exactly the same ids, and the suite fails if they differ

**Given** the README
**When** I follow its run section
**Then** it gives the start command, the command to obtain a token, and a `GET /transactions` call with the two host ports named, and each command works as written

**Given** the spine's open question on compose behaviour
**When** this story completes
**Then** the outcome for the PostgreSQL volume path, start-up order and the host-issued token is recorded, with any compose adjustment that was needed

**Given** the CI workflow
**When** it reaches the end-to-end stage
**Then** it starts the compose stack and this suite passes

**Given** a machine with a cold Docker cache, and then the same machine with images built
**When** `docker compose up` is timed to the point every service is healthy
**Then** both times are recorded in the story, with targets of ten minutes cold and two minutes warm on the CI runner
**And** the README states the memory Docker needs and the first-build time to expect

**Given** a stack that has run, been stopped with `docker compose down`, and is started again on its existing volumes
**When** it starts
**Then** every service reaches healthy, because migrations, the realm import and topic declaration are safe to repeat
**And** the README names `docker compose down -v` as the way to reset all data

## Epic 2: All four sources, isolated from each other

A customer sees transactions from card, EFT, cash voucher and point of sale. A failing or hung source does not stop the others and recovers on its own; an operator sees ingestion outcomes per source.

Stories 2.1 to 2.3 are independent of each other and can be built in parallel. The four sources share one mock process (ADR 0004), so "a source is down" means a failure injected on that source's endpoint.

### Story 2.1: EFT and bank-transfer transactions flow

As a customer,
I want my EFT and bank-transfer transactions collected alongside my card transactions,
So that I see my whole financial picture in one place.

**Covers:** FR1, FR2, FR6, FR7; NFR6, NFR13; AD-3, AD-12

**Acceptance Criteria:**

**Given** `mock-sources` is running
**When** I request the `EFT` endpoint for a demo customer
**Then** the response conforms to the `EFT` description in `contracts`, checked by a test against that description
**And** following its pagination to the end returns every record for that customer exactly once, in arrival order
**And** its payload shape and pagination scheme differ from those of every other source

**Given** the `EFT` mock data
**When** I inspect it
**Then** it is synthetic, belongs only to customers in the demo fixture, uses transaction ids unique across those customers, and contains no full card number
**And** its references and descriptions carry keywords the taxonomy's signals cover across several categories, including payroll, rent, tax and own-account transfers

**Given** the `EFT` adapter
**When** I read the code
**Then** it implements `TransactionSource` in its own package under `adapter.out.source`, with its own HTTP client and its own connect and response timeouts
**And** the `TransactionSource` port, the ingestion use case and the other adapters are unchanged; if the port had to change, the change and its reason are recorded in the story

**Given** a `EFT` record
**When** it is normalised
**Then** the canonical transaction has `source` `EFT`, the source's transaction id, a positive `amount`, `currency`, `direction` of `CREDIT` or `DEBIT` derived from how this source expresses direction, and `transactedAt` converted from the source's timestamp zone to UTC
**And** `mcc` and `maskedCardRef` are null

**Given** the `EFT` adapter is registered
**When** the scheduler fires
**Then** it polls `EFT` for every registered customer, the cursor row for each `(source, customer_id)` is inserted on first use, and the story needs no migration

**Given** the same `EFT` data is ingested repeatedly
**When** I count canonical transactions
**Then** there is exactly one per `(source, source_txn_id)`

**Given** the packaged `mock-sources` image
**When** the `EFT` adapter's contract test runs
**Then** it passes against that image and not a stub

**Given** the compose stack is running
**When** I call `GET /transactions` as a demo customer
**Then** the list includes that customer's `EFT` transactions with `source` `EFT`

### Story 2.2: Cash-voucher transactions flow

As a customer,
I want my cash-voucher transactions collected alongside my card transactions,
So that I see my whole financial picture in one place.

**Covers:** FR1, FR2, FR6, FR7; NFR6, NFR13; AD-3, AD-12

**Acceptance Criteria:**

**Given** `mock-sources` is running
**When** I request the `CASH_VOUCHER` endpoint for a demo customer
**Then** the response conforms to the `CASH_VOUCHER` description in `contracts`, checked by a test against that description
**And** following its pagination to the end returns every record for that customer exactly once, in arrival order
**And** its payload shape and pagination scheme differ from those of every other source

**Given** the `CASH_VOUCHER` mock data
**When** I inspect it
**Then** it is synthetic, belongs only to customers in the demo fixture, uses transaction ids unique across those customers, and contains no full card number
**And** it includes both voucher purchases and redemptions, with descriptions the taxonomy's signals cover

**Given** the `CASH_VOUCHER` adapter
**When** I read the code
**Then** it implements `TransactionSource` in its own package under `adapter.out.source`, with its own HTTP client and its own connect and response timeouts
**And** the `TransactionSource` port, the ingestion use case and the other adapters are unchanged; if the port had to change, the change and its reason are recorded in the story

**Given** a `CASH_VOUCHER` record
**When** it is normalised
**Then** the canonical transaction has `source` `CASH_VOUCHER`, the source's transaction id, a positive `amount`, `currency`, `direction` of `CREDIT` or `DEBIT` derived from how this source expresses direction, and `transactedAt` converted from the source's timestamp zone to UTC
**And** `mcc` and `maskedCardRef` are null

**Given** the `CASH_VOUCHER` adapter is registered
**When** the scheduler fires
**Then** it polls `CASH_VOUCHER` for every registered customer, the cursor row for each `(source, customer_id)` is inserted on first use, and the story needs no migration

**Given** the same `CASH_VOUCHER` data is ingested repeatedly
**When** I count canonical transactions
**Then** there is exactly one per `(source, source_txn_id)`

**Given** the packaged `mock-sources` image
**When** the `CASH_VOUCHER` adapter's contract test runs
**Then** it passes against that image and not a stub

**Given** the compose stack is running
**When** I call `GET /transactions` as a demo customer
**Then** the list includes that customer's `CASH_VOUCHER` transactions with `source` `CASH_VOUCHER`

### Story 2.3: Point-of-sale transactions flow

As a customer,
I want my merchant point-of-sale transactions collected alongside my card transactions,
So that I see my whole financial picture in one place.

**Covers:** FR1, FR2, FR6, FR7; NFR6, NFR13; AD-3, AD-12

**Acceptance Criteria:**

**Given** `mock-sources` is running
**When** I request the `POS` endpoint for a demo customer
**Then** the response conforms to the `POS` description in `contracts`, checked by a test against that description
**And** following its pagination to the end returns every record for that customer exactly once, in arrival order
**And** its payload shape and pagination scheme differ from those of every other source

**Given** the `POS` mock data
**When** I inspect it
**Then** it is synthetic, belongs only to customers in the demo fixture, uses transaction ids unique across those customers, and contains no full card number
**And** it includes settlement credits that the taxonomy's signals map to sales revenue

**Given** the `POS` adapter
**When** I read the code
**Then** it implements `TransactionSource` in its own package under `adapter.out.source`, with its own HTTP client and its own connect and response timeouts
**And** the `TransactionSource` port, the ingestion use case and the other adapters are unchanged; if the port had to change, the change and its reason are recorded in the story

**Given** a `POS` record
**When** it is normalised
**Then** the canonical transaction has `source` `POS`, the source's transaction id, a positive `amount`, `currency`, `direction` of `CREDIT` or `DEBIT` derived from how this source expresses direction, and `transactedAt` converted from the source's timestamp zone to UTC
**And** `mcc` and `maskedCardRef` are null unless the `POS` description supplies them, in which case the card reference is masked as `****1234`

**Given** the `POS` adapter is registered
**When** the scheduler fires
**Then** it polls `POS` for every registered customer, the cursor row for each `(source, customer_id)` is inserted on first use, and the story needs no migration

**Given** the same `POS` data is ingested repeatedly
**When** I count canonical transactions
**Then** there is exactly one per `(source, source_txn_id)`

**Given** the packaged `mock-sources` image
**When** the `POS` adapter's contract test runs
**Then** it passes against that image and not a stub

**Given** the compose stack is running
**When** I call `GET /transactions` as a demo customer
**Then** the list includes that customer's `POS` transactions with `source` `POS`

### Story 2.4: A failing source cannot hurt the others

As a customer,
I want a slow or failing source to leave my other sources unaffected and to recover by itself,
So that one bad downstream system does not cost me the rest of my data.

**Covers:** FR3, FR4, FR5; NFR8, NFR9; AD-12, AD-13

**Acceptance Criteria:**

**Given** `mock-sources` is running
**When** I call its admin endpoint for one source
**Then** I can set added latency, a hang, and an error rate for that source alone, read the current settings, and reset them
**And** the other three sources behave normally
**And** the admin endpoint is published on a host port, needs no token, and is documented as a test and demonstration control over synthetic data

**Given** each of the four adapters
**When** I read its configuration
**Then** it has its own named Resilience4j circuit breaker and bulkhead, configured in application properties, and a retry that applies only to the idempotent page fetch
**And** Resilience4j annotations appear only on classes under `adapter.out`, which the ArchUnit test enforces
**And** `spring-boot-starter-aspectj` is present, and the annotated methods are called from another bean

**Given** the scheduler
**When** one source hangs
**Then** polling of the other sources is neither delayed nor skipped, because each source is polled on an independent execution

**Given** one source is set to fail every call
**When** its failure threshold is reached
**Then** that source's circuit breaker opens and further calls are rejected without reaching the mock
**And** the breakers of the other three sources stay closed
**And** transactions from the other three sources continue to be ingested and published

**Given** one source is set to hang
**When** its bulkhead is full
**Then** further calls to that source are rejected, and calls to the other sources are served

**Given** a source call fails or is rejected
**When** the unit of work ends
**Then** the cursor for that source and customer is unchanged and no partial page is stored

**Given** a source whose breaker is open
**When** the failure is reset and the breaker's wait period passes
**Then** the breaker moves through half-open to closed without any manual step
**And** the next poll ingests every record that arrived during the failure, exactly once

**Given** a transient failure on a page fetch
**When** the retry runs
**Then** the fetch succeeds on a later attempt and no transaction is duplicated

### Story 2.5: An operator sees outcomes per source, and isolation is proven end to end

As an operator,
I want ingestion outcomes measured per source,
So that I can tell which source is unhealthy without reading logs.

**Covers:** FR36, FR4, FR5; NFR5, NFR8, NFR13; AD-14

**Acceptance Criteria:**

**Given** `ingestion-service` is polling
**When** I read its metrics
**Then** a counter of ingestion units tagged by `source` and `outcome` (`success`, `failure`, `rejected`) a counter of records ingested tagged by `source`, and a counter of records rejected during normalisation tagged by `source` are exposed
**And** the circuit breaker and bulkhead metrics of each named instance are exposed through Micrometer
**And** the metrics are exported over OTLP

**Given** any metric
**When** I read its tags
**Then** they hold only `source`, `outcome` and instance names; no customer id, description or card reference

**Given** the compose stack is running
**When** the `e2e-tests` suite fails one source through the admin endpoint
**Then** new transactions from the other three sources keep appearing in `GET /transactions`
**And** the failed source's `failure` or `rejected` counter rises while the others' `success` counters rise

**Given** the suite then resets the failure
**When** it waits
**Then** the transactions the failed source accumulated appear in `GET /transactions` without any manual step, each exactly once

**Given** the README
**When** I read its section on sources
**Then** it explains how to fail and heal a source with the admin endpoint and what to observe, with commands that work as written

**Given** `GET /transactions` for a demo customer after start-up
**When** I group the result by `source`
**Then** all four sources are present

## Epic 3: Transactions are categorised

A customer sees each transaction gain a category from the fixed taxonomy shortly after it appears, and can read the taxonomy. With the categoriser stopped, new transactions still appear as awaiting categorisation.

Decisions for this epic:

- Strategy choice follows the data, not the source: a transaction with an `mcc` is categorised by the MCC strategy, one without by the keyword strategy. No rule branches on `source`.
- A transaction whose `mcc` has no mapping is `UNCATEGORISED`; it does not fall through to keywords.
- Keyword rules match whole words in `description`, case-insensitively, in an explicit priority order; the first match wins.
- `strategyId` is `MCC`, `KEYWORD` or `FALLBACK`.
- Stories 3.1 and 3.2 are independent of each other.

### Story 3.1: A customer can read the taxonomy

As a customer,
I want to read the list of category groups and categories,
So that I know what my transactions can be categorised as and which codes exist.

**Covers:** FR41; NFR11; AD-8, AD-10

**Acceptance Criteria:**

**Given** the `contracts` module
**When** I open the taxonomy file
**Then** it holds every group and category of `category-taxonomy.md` (20 categories in 7 groups) with a group code, a category code, display names and an `excludedFromSpend` flag
**And** codes are upper snake case
**And** only `TRANSFERS` has `excludedFromSpend` true
**And** `UNCATEGORISED` is the only category of the group `UNCATEGORISED`

**Given** the `query` schema
**When** the migration for this story runs
**Then** it creates `category_group` and `category`, seeded from the taxonomy file, and no other table

**Given** the `query-api` tests
**When** the seeded tables differ from the taxonomy file in any code, name, grouping or flag
**Then** a test fails

**Given** a valid token
**When** I call `GET /categories`
**Then** I receive every group with its code and display name, each containing its categories with code, display name and `excludedFromSpend`
**And** the result is the same for every customer

**Given** no valid token
**When** I call `GET /categories`
**Then** the response is `401` as a problem-details body

**Given** `docs/openapi`
**When** the build runs
**Then** the committed `query-api` description includes `GET /categories`

### Story 3.2: Rules decide a category for any transaction

As a customer,
I want every transaction to be given a category by clear rules,
So that my spending is organised without my doing it by hand.

**Covers:** FR15, FR16, FR17; NFR12; AD-2, AD-7, AD-8, AD-13

**Acceptance Criteria:**

**Given** the `categoriser` schema
**When** the service's migrations run
**Then** they create `category_group` and `category` seeded from the taxonomy file, `mcc_mapping`, `keyword_rule` with a priority, and `ruleset_version` set to 1
**And** every mapping and rule refers to a category code that exists in the taxonomy
**And** a test fails when the categoriser's taxonomy tables differ from the taxonomy file

**Given** a transaction with an `mcc` that has a mapping
**When** it is categorised
**Then** the result is the mapped category with `strategyId` `MCC`

**Given** a transaction with the `mcc` `0742`
**When** it is categorised
**Then** the code is matched as the four-character string `0742`, not as a number

**Given** a transaction with an `mcc` that has no mapping
**When** it is categorised
**Then** the result is `UNCATEGORISED` with `strategyId` `FALLBACK`, and keyword rules are not consulted

**Given** a transaction without an `mcc` whose description contains a rule's keyword as a whole word, in any letter case
**When** it is categorised
**Then** the result is that rule's category with `strategyId` `KEYWORD`
**And** a word is bounded by the start or end of the description or by any character that is not a letter or a digit

**Given** a description containing "parent" and a rule for the keyword "rent"
**When** it is categorised
**Then** the rule does not match

**Given** a description matching two keyword rules
**When** it is categorised
**Then** the rule with the higher priority wins

**Given** a transaction that no rule matches
**When** it is categorised
**Then** the result is `UNCATEGORISED` with `strategyId` `FALLBACK`
**And** the categoriser never returns a null or empty category

**Given** the strategy chain
**When** I read it
**Then** strategies implement `CategorisationStrategy`, run in a defined order, and the first match wins, with the fallback last
**And** the order has a documented position ahead of the global rules for per-customer merchant rules, which are not built

**Given** a test that registers an additional strategy
**When** it runs
**Then** the new strategy takes part in the chain without any existing strategy or the chain being modified

**Given** the rule code
**When** I search it
**Then** no rule or strategy branches on `source` or on any customer type
**And** `domain` and `application` import no framework, and the rules are unit-tested without containers

**Given** every result
**When** I read it
**Then** it carries the current `rulesetVersion`
**And** a migration that changes the MCC map or the keyword rules raises `ruleset_version`

### Story 3.3: Every ingested transaction gets a categorised event

As a downstream consumer of categorised transactions,
I want a categorised event for every ingested transaction,
So that the read model, and later a fraud or rules engine, can act on categories.

**Covers:** FR14; NFR5, NFR10; AD-4, AD-5, AD-6, AD-15

**Acceptance Criteria:**

**Given** the `contracts` module
**When** I open the event schemas
**Then** a `TransactionCategorised` event embeds `CanonicalTransaction` and adds `eventId`, `occurredAt`, `categoryCode`, `strategyId` and `rulesetVersion`
**And** it carries the category code and never a category name

**Given** `categoriser-service` starts
**When** I list topics
**Then** `txagg.transaction.categorised.v1` exists, declared by `categoriser-service`, as does the dead-letter topic `txagg.transaction.ingested.v1.txagg.categoriser.dlt`

**Given** a `TransactionIngested` event
**When** the categoriser consumes it in the consumer group `txagg.categoriser`
**Then** it publishes one `TransactionCategorised` event keyed by the customer id, whose embedded `CanonicalTransaction` equals the consumed one field for field
**And** the schema is registered as `txagg.transaction.categorised.v1-value`

**Given** an event has been consumed
**When** the produce is not acknowledged
**Then** the consumed offset is not committed and the event is processed again
**And** the categoriser writes no per-transaction state and uses no outbox

**Given** the same ingested event is delivered twice
**When** both are processed
**Then** both categorised events carry the same `categoryCode`, `strategyId` and `rulesetVersion`

**Given** a record that cannot be deserialised or fails validation
**When** it is consumed
**Then** it goes to the dead-letter topic and consumption continues

**Given** the broker, registry or database is unavailable
**When** an event is consumed
**Then** it is retried with backoff without limit and nothing goes to the dead-letter topic

**Given** any log line or span attribute from the categoriser
**When** I read it
**Then** it carries only `transactionId`, `customerId`, `eventId`, `source` and category codes, never the description the rules read

**Given** an integration test with Testcontainers
**When** it publishes one ingested event with a mapped `mcc`, one whose description matches a keyword rule, and one matching nothing
**Then** it reads three categorised events with the expected category codes, the third being `UNCATEGORISED`

**Given** `categoriser-service` starts before `txagg.transaction.ingested.v1` has been declared
**When** the topic is created later
**Then** the service has stayed live throughout and begins consuming without a restart

### Story 3.4: A customer sees categories on their transactions

As a customer,
I want each transaction to show its category once it has been categorised,
So that I understand what each transaction was for.

**Covers:** FR18, FR24; AD-6, AD-7, AD-8

**Acceptance Criteria:**

**Given** a `PENDING` transaction in the read model
**When** its `TransactionCategorised` event is consumed
**Then** the row has that category, status `CATEGORISED` and the event's `rulesetVersion`

**Given** a `TransactionCategorised` event for a transaction that is not in the read model
**When** it is consumed
**Then** a row is inserted from the embedded `CanonicalTransaction` with the category and status `CATEGORISED`
**And** when the `TransactionIngested` event for that transaction arrives afterwards, the row is unchanged

**Given** the two events of one transaction
**When** they are applied in either order
**Then** the resulting row is identical

**Given** a `CATEGORISED` transaction
**When** a categorised event arrives with a `rulesetVersion` lower than the stored one
**Then** the row is unchanged
**And** an event with an equal or higher `rulesetVersion` is applied

**Given** the same categorised event is delivered twice
**When** both are consumed
**Then** the row is the same as after the first

**Given** a transaction with status `OVERRIDDEN`
**When** a categorised event arrives
**Then** the row is unchanged (the status is first set in Epic 5; the guard is unit-tested here)

**Given** the projection code
**When** I trace it
**Then** the categorised event is applied through the same transition use case as the ingested event

**Given** a categorised transaction
**When** I call `GET /transactions`
**Then** it shows `categorisationStatus` `CATEGORISED`, with the category code and display name and the group code and display name
**And** a transaction the rules could not match shows the category `UNCATEGORISED` with status `CATEGORISED`

**Given** a transaction awaiting categorisation
**When** I call `GET /transactions`
**Then** it shows status `PENDING` with a null category and group, and never `UNCATEGORISED`

**Given** a record on the categorised topic that cannot be deserialised or fails validation
**When** it is consumed
**Then** it goes to `txagg.transaction.categorised.v1.txagg.query.dlt`, declared by `query-api`

**Given** `docs/openapi`
**When** the build runs
**Then** the committed description shows the category fields and the three status values

### Story 3.5: A categoriser outage delays categories, not visibility

As a customer,
I want my new transactions to stay visible when categorisation is down,
So that a categorisation fault never hides my money movements.

**Covers:** FR18; NFR8, NFR13; AD-15

**Acceptance Criteria:**

**Given** the compose stack is running and the `e2e-tests` suite stops the `categoriser-service` container
**When** new transactions arrive at the mock sources
**Then** they appear in `GET /transactions` with status `PENDING` and no category
**And** none of them is shown as `UNCATEGORISED`

**Given** the suite then starts the `categoriser-service` container
**When** it waits
**Then** those transactions change to `CATEGORISED` with a category, without any manual step, each exactly once

**Given** the demo data of all four sources after start-up
**When** the suite groups a demo customer's categorised transactions by category
**Then** they fall into several categories across more than one group, with every source contributing at least one transaction that is not `UNCATEGORISED`
**And** at least one transaction is `UNCATEGORISED`, so the fallback is visible
**And** the mock data and the seeded rules are adjusted until this holds, raising `ruleset_version` when the rules change

**Given** the README
**When** I read its categorisation section
**Then** it explains the three statuses, the difference between awaiting categorisation and Uncategorised, and how to stop and start the categoriser to see it, with commands that work as written

## Epic 4: Aggregates

A customer retrieves spend by category and group, by period and by source, and cash flow, with amounts awaiting categorisation shown separately and days defined by the Johannesburg business date.

Decisions for this epic, common to every aggregate endpoint:

- `from` and `to` are required ISO dates, inclusive, read as business dates. `from` after `to`, or a range longer than 366 days, is refused with `400`.
- Period granularity is `day`, `week` (ISO week, starting Monday) or `month` (calendar month). A period cut by the range is reported with its actual start and end dates.
- Period series are dense: a period with no transactions is returned with zeros.
- Every response is a list of currency blocks, each with its own totals. There is no total across currencies.
- Spend is debits only. Credits are visible through cash flow.
- In spend endpoints the awaiting-categorisation figure is the `PENDING` debit amount.
- The by-category breakdown lists only categories with non-zero spend in the range.
- Aggregate endpoints take no `source` filter in this build.

### Story 4.1: A customer retrieves their cash flow

As a customer,
I want my inflows, outflows and net movement per period,
So that I can see whether money is coming in faster than it goes out.

**Covers:** FR28, FR30; NFR2; AD-9, AD-10

**Acceptance Criteria:**

**Given** the `query` schema
**When** the migration for this story runs
**Then** it creates `daily_rollup` keyed by `(customer_id, business_date, currency, source, direction, category_code)`, with amounts awaiting categorisation held under a distinct pending marker that is not a category
**And** it fills the table from the transactions already in `read_transaction`, grouped by their stored `business_date`
**And** a check constraint refuses a negative rollup amount
**And** it creates no other table

**Given** a `transactedAt`
**When** its business date is needed
**Then** it is the `business_date` stored on the read-model row by the function of Story 1.6; rollup code computes no date of its own

**Given** any transition of a read-model transaction (insert as `PENDING`, insert as `CATEGORISED`, `PENDING` to `CATEGORISED`, a change of category)
**When** the transition use case applies it
**Then** it locks the row, computes the rollup change from the row's state before and after, and writes the row and the rollup change in one database transaction
**And** a transition that changes nothing, such as a redelivered event, changes no rollup

**Given** any sequence of ingested and categorised events, with redeliveries and in either order
**When** it has been applied
**Then** every rollup equals the sum over `read_transaction` for its key, checked by a reconciliation test that generates such sequences

**Given** a valid token
**When** I call `GET /aggregates/cash-flow` with `from`, `to` and `granularity`
**Then** each currency block lists every period in the range with `inflow` (credits), `outflow` (debits) and `net` (inflow minus outflow, negative when more went out), as decimal strings
**And** every transaction counts, whatever its status or category, including `PENDING` ones and transfers

**Given** a range with periods that have no transactions
**When** I call the endpoint
**Then** those periods are returned with zeros

**Given** a missing or malformed `from` or `to`, `from` after `to`, a range longer than 366 days, or an unknown `granularity`
**When** I call the endpoint
**Then** the response is `400` as a problem-details body

**Given** the endpoint's query class
**When** I read it
**Then** it reads `daily_rollup` only and never `read_transaction`

**Given** two customers
**When** each calls the endpoint
**Then** each receives totals from their own transactions only

**Given** a range of a single day (`from` equal to `to`) and a range of exactly 366 days
**When** I call the endpoint
**Then** both are accepted

### Story 4.2: A customer retrieves spend by category and group

As a customer,
I want my spending totalled by category and by category group,
So that I can see where my money goes.

**Covers:** FR25, FR29; AD-8, AD-9

**Acceptance Criteria:**

**Given** a valid token
**When** I call `GET /aggregates/spend/by-category` with `from` and `to`
**Then** each currency block lists the groups with spend in the range, each with its total and its categories, each category with its total, with codes and display names
**And** each group total equals the sum of its categories, and the block's `totalSpend` equals the sum of its groups

**Given** the transactions in the range
**When** spend is totalled
**Then** it counts `DEBIT` amounts with status `CATEGORISED` or `OVERRIDDEN` whose category is not `excludedFromSpend`
**And** credits are in no spend total

**Given** debits categorised as `TRANSFERS`
**When** I read the response
**Then** they appear in no category, group or total

**Given** debits with status `PENDING`
**When** I read the response
**Then** their sum is reported as `awaitingCategorisation` beside `totalSpend`, and is inside no category, group or total

**Given** debits categorised as `UNCATEGORISED`
**When** I read the response
**Then** they appear under the category and group `UNCATEGORISED` and count toward `totalSpend`

**Given** a category with no spend in the range
**When** I read the response
**Then** it is absent

**Given** transactions in two currencies
**When** I read the response
**Then** each currency has its own block, and no figure adds amounts of different currencies

**Given** a `PENDING` debit that is then categorised
**When** I call the endpoint before and after
**Then** its amount moves from `awaitingCategorisation` to its category and group, and `totalSpend` rises by that amount unless the category is `TRANSFERS`

**Given** the endpoint's query class
**When** I read it
**Then** group totals come from joining `daily_rollup` to the taxonomy tables, and it does not read `read_transaction`

**Given** invalid range parameters
**When** I call the endpoint
**Then** the response is `400` as a problem-details body

### Story 4.3: A customer retrieves spend by period and by source

As a customer,
I want my spending totalled over time and by where it came from,
So that I can see trends and which channel my money leaves through.

**Covers:** FR26, FR27, FR29; AD-9

**Acceptance Criteria:**

**Given** a valid token
**When** I call `GET /aggregates/spend/by-period` with `from`, `to` and `granularity`
**Then** each currency block lists every period in the range with its `spend` and its `awaitingCategorisation`, using the spend rules of Story 4.2
**And** periods with no transactions are returned with zeros

**Given** `granularity` `week`
**When** I read the periods
**Then** each starts on a Monday, except a first or last period cut by the range, which carries its actual start and end dates

**Given** `granularity` `month`
**When** I read the periods
**Then** each is a calendar month, cut by the range in the same way

**Given** a valid token
**When** I call `GET /aggregates/spend/by-source` with `from` and `to`
**Then** each currency block lists each source with spend or pending debits in the range, with its `spend` and `awaitingCategorisation`

**Given** the same range
**When** I compare the three spend endpoints
**Then** for each currency the sum of period spend, the sum of source spend and `totalSpend` by category are equal, and so are the three awaiting-categorisation figures

**Given** invalid range parameters or an unknown `granularity`
**When** I call either endpoint
**Then** the response is `400` as a problem-details body

**Given** either endpoint's query class
**When** I read it
**Then** it reads `daily_rollup` only

**Given** `granularity` `week` and a range that crosses the end of a year
**When** I read the periods
**Then** the week containing 31 December and 1 January is one period, and no day is counted twice or missed

### Story 4.4: Aggregates match hand-computed totals

As a reviewer,
I want the aggregates checked against totals worked out by hand,
So that I can trust the figures the API reports.

**Covers:** FR25 to FR30; NFR13, NFR14; AD-9

**Acceptance Criteria:**

**Given** a known data set seeded for one customer, with its expected totals written out by hand in the test resources
**When** the API tests call each of the four aggregate endpoints
**Then** every returned figure equals the hand-computed one to four decimal places

**Given** that data set
**When** I inspect it
**Then** it includes debits and credits, all four sources, at least two currencies, transfers, transactions awaiting categorisation, an `UNCATEGORISED` transaction, and a transaction at 01:00 Johannesburg time on a date boundary

**Given** the transaction at 01:00 Johannesburg time
**When** I read daily cash flow and daily spend
**Then** it counts toward that Johannesburg date, not the UTC date before it

**Given** totals for a past day have been read
**When** a transaction with a `transactedAt` on that day arrives late and I read again
**Then** that day's totals include it

**Given** the compose stack is running
**When** the `e2e-tests` suite reads the transaction list and the aggregates for a demo customer over the same range
**Then** cash flow equals the sums of the listed credits and debits, and spend plus transfers plus awaiting categorisation equals the listed debits, per currency

**Given** `docs/openapi`
**When** the build runs
**Then** the committed description includes the four aggregate endpoints with their parameters and states that amounts awaiting categorisation are reported separately and that transfers are excluded from spend

**Given** the README
**When** I read its aggregates section
**Then** it gives a working call for each endpoint and explains the business date, the spend rules and the per-currency shape

## Epic 5: Find and correct transactions

A customer filters and searches their transactions, fetches one by id, and overrides a category; the override wins everywhere, including in aggregates.

Decisions for this epic:

- Search is a case-insensitive substring match on `description` using `ILIKE`, scoped to the customer. A `pg_trgm` index is named in the docs as the production path.
- An override is `PUT /transactions/{id}/category`. It is stored on the transaction row; there is no override history and no way to remove an override in this build, which the docs name as future work.
- Any category of the taxonomy may be chosen, including `TRANSFERS` and `UNCATEGORISED`.
- Stories 5.1 to 5.3 are independent of each other and of Epic 4. If the schedule slips, Story 5.3 is cut first.

### Story 5.1: A customer fetches one transaction

As a customer,
I want to fetch a single transaction by its id,
So that I can look at one transaction without paging through a list.

**Covers:** FR40, FR32; NFR11; AD-10

**Acceptance Criteria:**

**Given** a valid token and the id of one of my transactions
**When** I call `GET /transactions/{id}`
**Then** I receive that transaction in the same shape as an item of `GET /transactions`

**Given** the id of another customer's transaction
**When** I call `GET /transactions/{id}`
**Then** the response is `404` as a problem-details body, identical to the response for an id that does not exist

**Given** an id that is not a UUID
**When** I call `GET /transactions/{id}`
**Then** the response is `400` as a problem-details body

**Given** no valid token
**When** I call `GET /transactions/{id}`
**Then** the response is `401` as a problem-details body

**Given** `docs/openapi`
**When** the build runs
**Then** the committed description includes the endpoint

### Story 5.2: A customer filters their transactions

As a customer,
I want to narrow my transaction list by date, category, source, direction, status and amount,
So that I can find the transactions I care about.

**Covers:** FR22; NFR11, NFR13; AD-10

**Acceptance Criteria:**

**Given** a valid token
**When** I call `GET /transactions` with any of `from`, `to`, `categoryCode`, `groupCode`, `source`, `direction`, `status`, `minAmount` and `maxAmount`
**Then** I receive exactly my transactions that satisfy every filter given, in the usual order

**Given** `from` and `to`
**When** the filter is applied
**Then** they are inclusive business dates compared with the stored `business_date`, so a transaction at 01:00 Johannesburg time matches that Johannesburg date

**Given** `minAmount` and `maxAmount`
**When** the filter is applied
**Then** they are inclusive decimal bounds on the transaction's magnitude

**Given** `groupCode`
**When** the filter is applied
**Then** it matches transactions whose category belongs to that group
**And** `groupCode` given with a `categoryCode` from another group returns an empty list

**Given** `status=PENDING` together with a `categoryCode`
**When** I call the endpoint
**Then** the result is an empty list, not an error

**Given** a filtered result larger than `limit`
**When** I follow the cursor to the end
**Then** every matching transaction is returned exactly once in a stable order

**Given** a cursor from one request
**When** I use it with different filters
**Then** the response is `400` as a problem-details body

**Given** an unknown `source`, `direction` or `status`, a category or group code that is not in the taxonomy, a malformed date or amount, `from` after `to`, a negative amount bound, or `minAmount` above `maxAmount`
**When** I call the endpoint
**Then** the response is `400` as a problem-details body naming the parameter

**Given** another customer's transactions that satisfy the filters
**When** I call the endpoint
**Then** none of them is returned

**Given** the migration for this story
**When** it runs
**Then** it adds only the indexes the filters need, each starting with `customer_id`

**Given** the API test suite
**When** it runs
**Then** it covers each filter alone, several combined, and pagination under a filter, against a seeded data set

**Given** `docs/openapi`
**When** the build runs
**Then** the committed description lists every filter with its allowed values

### Story 5.3: A customer searches their transactions

As a customer,
I want to search my transactions by text,
So that I can find a transaction when I remember a word from it.

**Covers:** FR23; NFR5; AD-10, AD-14

**Acceptance Criteria:**

**Given** a valid token
**When** I call `GET /transactions` with `q`
**Then** I receive exactly my transactions whose `description` contains `q`, ignoring letter case, in the usual order

**Given** `q` together with filters
**When** I call the endpoint
**Then** the result satisfies the search and every filter, and pagination is stable

**Given** `q` containing `%` or `_`
**When** I call the endpoint
**Then** those characters are matched literally

**Given** `q` shorter than 2 or longer than 100 characters
**When** I call the endpoint
**Then** the response is `400` as a problem-details body

**Given** another customer's transaction whose description contains `q`
**When** I call the endpoint
**Then** it is not returned

**Given** any log line, span attribute or metric written while serving a search
**When** I read it
**Then** it does not contain `q`

**Given** the docs
**When** I read the search note
**Then** it states the technique used and names a trigram index as the production path

### Story 5.4: A customer overrides a category, and it sticks

As a customer,
I want to set the category of one of my transactions myself,
So that my totals reflect what the transaction was really for.

**Covers:** FR19, FR20; NFR11, NFR13; AD-6, AD-7, AD-9, AD-10

**Acceptance Criteria:**

**Given** a valid token and one of my transactions with status `CATEGORISED`
**When** I call `PUT /transactions/{id}/category` with a `categoryCode` from the taxonomy
**Then** the response is `200` with the transaction showing that category, its group and status `OVERRIDDEN`
**And** `GET /transactions` and `GET /transactions/{id}` show the same

**Given** one of my transactions with status `PENDING`
**When** I override its category
**Then** the override is accepted and the status becomes `OVERRIDDEN`

**Given** an overridden transaction
**When** I override it again with another category
**Then** the new category replaces the old one
**And** repeating a request with the same category changes nothing and returns `200`

**Given** a `categoryCode` that is not in the taxonomy
**When** I call the endpoint
**Then** the response is `422` as a problem-details body and the transaction is unchanged
**And** a malformed or empty body is refused with `400`

**Given** another customer's transaction or an unknown id
**When** I call the endpoint
**Then** the response is `404` as a problem-details body and nothing changes

**Given** a customer id supplied in the body or query
**When** I call the endpoint
**Then** it has no effect; ownership is decided by the token's `customer_id` claim alone

**Given** an override
**When** it is applied
**Then** it goes through the transition use case: the row is locked, and the row, `overridden_at` and the rollup change commit in one database transaction
**And** the migration adds only the `overridden_at` column

**Given** a debit moved by override from one category to another
**When** I read spend by category for its date
**Then** the amount has left the old category and group and joined the new ones, and cash flow is unchanged

**Given** a `PENDING` debit that I override
**When** I read the spend endpoints
**Then** its amount has moved from `awaitingCategorisation` into the chosen category

**Given** a debit I override to `TRANSFERS`
**When** I read the spend endpoints
**Then** it is in no spend total

**Given** an `OVERRIDDEN` transaction
**When** a `TransactionCategorised` event for it arrives, first time or redelivered, with any `rulesetVersion`
**Then** the transaction and every rollup are unchanged

**Given** an override racing a categorised event for the same transaction
**When** both are applied in either order
**Then** the final state is the override, and the rollups reconcile with the read model

**Given** the reconciliation test of Story 4.1
**When** overrides are added to its generated sequences
**Then** every rollup still equals the sum over `read_transaction`

**Given** the compose stack is running
**When** the `e2e-tests` suite overrides a demo transaction
**Then** the transaction list and all four aggregate endpoints reflect the chosen category

**Given** `docs/openapi` and the README
**When** the build runs and I read the override section
**Then** the endpoint is described with its `200`, `400`, `404` and `422` responses, and the README gives a working call and states that an override cannot be removed in this build

## Epic 6: On-demand sync

A customer requests a sync of their own data and follows its progress per source, with one sync in flight at a time and a cooldown between syncs.

Decisions for this epic:

- Overall status is `IN_PROGRESS`, `COMPLETE` (every source `DONE` and the sync's outbox rows published), `PARTIAL` (at least one source `DONE` and at least one `FAILED`, with the rows of the `DONE` sources published) or `FAILED` (every source `FAILED`).
- The cooldown starts when a sync ends as `COMPLETE` or `PARTIAL`. A `FAILED` sync starts no cooldown.
- A request while a sync is in flight returns `202` with that sync's `Location`.
- A token whose customer is not in the customer registry is refused with `403`; customers are not registered on demand.
- A per-source failure carries a `failureReason` code (`SOURCE_UNAVAILABLE`, `TIMEOUT`, `REJECTED`) and no free text.
- Sync rows are kept; there is no clean-up job and no `GET /syncs` list.
- If the schedule slips, this epic is cut after transaction search.

### Story 6.1: A customer requests a sync and follows it

As a customer,
I want to ask for my data to be refreshed now and see how each source is doing,
So that I do not have to wait for the next scheduled poll.

**Covers:** FR9, FR10, FR31, FR32, FR33; NFR5, NFR11; AD-3, AD-10, AD-11

**Acceptance Criteria:**

**Given** `ingestion-service`
**When** I read its security configuration
**Then** it is an OAuth2 resource server with the same `jwk-set-uri`, `issuer-uri` and `audiences` settings as `query-api`, and its own copies of the authentication entry point and access-denied handler, producing the same problem-details bodies as `query-api`
**And** API versioning is configured with the same two properties as `query-api`
**And** its Swagger UI and API description are viewable without a token, as on `query-api`, and every other endpoint except health needs one

**Given** the `ingestion` schema
**When** the migration for this story runs
**Then** it creates `sync_job` and `sync_source_status` and no other table

**Given** a valid token for a registered customer
**When** I call `POST /syncs`
**Then** the response is `202` with `Location: /syncs/{id}` and is returned before any source has been fetched
**And** the sync is created for the customer in the token's `customer_id` claim; no customer id is read from the path, query or body

**Given** a sync has been created
**When** it runs
**Then** it invokes the same "fetch one source for one customer from its cursor" use case as scheduled polling, once per source, fetching every page from the cursor
**And** each source runs isolated from the others, so a hung or failing source does not delay the rest

**Given** an integration test with the scheduler switched off by a property
**When** it emits records at the mock, calls `POST /syncs` and waits for `COMPLETE`
**Then** the new transactions are stored and published, which shows that a sync ingests without waiting for a scheduled poll

**Given** a sync of mine
**When** I call `GET /syncs/{id}`
**Then** I receive its overall status, its request and completion times with the business-zone offset, and one entry per source with status `IN_PROGRESS`, `DONE` or `FAILED`

**Given** a source whose unit ends normally
**When** I read the sync
**Then** that source is `DONE`

**Given** a source whose call fails, times out or is rejected by its circuit breaker or bulkhead
**When** I read the sync
**Then** that source is `FAILED` with a `failureReason` of `SOURCE_UNAVAILABLE`, `TIMEOUT` or `REJECTED`
**And** the other sources finish as `DONE`

**Given** a source whose cursor is already claimed by a scheduled unit
**When** the sync reaches that source
**Then** the source is reported `IN_PROGRESS` while the sync retries the claim at a short interval
**And** once it holds the claim the sync runs its own unit for that source and reports that run's outcome as `DONE` or `FAILED`, so records that arrived after the scheduled unit's fetch are ingested too
**And** if the claim is not obtained within `txagg.sync.source-wait` (30 seconds by default) the source is `FAILED` with `failureReason` `TIMEOUT`

**Given** every source is `DONE` but some outbox rows written during the sync are not yet published
**When** I read the sync
**Then** the overall status is `IN_PROGRESS`
**And** it becomes `COMPLETE` once the relay has published past the highest outbox id each source unit recorded, with no change to the relay's behaviour

**Given** sources that end differently
**When** the sync ends
**Then** the overall status is `PARTIAL` if at least one source is `DONE` and at least one `FAILED`, and `FAILED` if every source is `FAILED`

**Given** a sync is `IN_PROGRESS` and the service is killed
**When** the service starts again
**Then** that sync and its unfinished sources are marked `FAILED`, so the customer is not blocked

**Given** a valid token whose customer is not in the customer registry
**When** I call `POST /syncs`
**Then** the response is `403` as a problem-details body and no sync is created

**Given** another customer's sync id or an unknown id
**When** I call `GET /syncs/{id}`
**Then** the response is `404` as a problem-details body
**And** a request without a valid token to either endpoint is `401`

**Given** any log line or span from a sync
**When** I read it
**Then** it carries only `syncId`, `customerId` and `source`

### Story 6.2: One sync at a time, with a cooldown

As a customer,
I want repeated sync requests handled sensibly,
So that I get one clear answer and the sources are not flooded.

**Covers:** FR11, FR12; NFR3; AD-11

**Acceptance Criteria:**

**Given** the `sync_job` table
**When** the migration for this story runs
**Then** a unique partial index allows at most one `IN_PROGRESS` sync per customer
**And** the code uses no application lock to enforce it

**Given** I have a sync in flight
**When** I call `POST /syncs` again
**Then** the response is `202` with the `Location` of the sync already in flight, and no second sync is created

**Given** many concurrent `POST /syncs` requests for one customer with no sync in flight
**When** they are processed
**Then** exactly one sync is created and every response carries its `Location`

**Given** another customer has a sync in flight
**When** I call `POST /syncs`
**Then** my sync is created

**Given** my last sync ended as `COMPLETE` or `PARTIAL` less than the cooldown ago
**When** I call `POST /syncs`
**Then** the response is `429` as a problem-details body with `Retry-After` in whole seconds, rounded up, and no sync is created

**Given** the cooldown has passed, measured with the injected `Clock`
**When** I call `POST /syncs`
**Then** a new sync is created

**Given** my last sync ended as `FAILED`
**When** I call `POST /syncs` straight away
**Then** a new sync is created

**Given** `txagg.sync.cooldown`
**When** it is unset
**Then** the cooldown is 60 seconds
**And** setting it changes the cooldown without a code change

**Given** two requests arriving as a sync completes
**When** they are processed
**Then** each is answered either with the in-flight sync or with `429`, and never with a second sync inside the cooldown

### Story 6.3: Sync is proven end to end, with one token for two services

As a customer,
I want the same sign-in to work for syncing and for reading,
So that the two services behave as one API.

**Covers:** FR9, FR10, FR31, FR32; NFR13, NFR14; AD-10, AD-11

**Acceptance Criteria:**

**Given** one token issued by Keycloak for a demo user
**When** I call `GET /transactions` on `query-api` and `POST /syncs` on `ingestion-service`
**Then** both accept it

**Given** a request with no token, an expired token, a wrong audience, or no `customer_id` claim
**When** I send it to each service
**Then** both answer with the same status, the same problem-details shape and the same `type` code
**And** every `type` code either service can return is listed in `docs/problem-types.md`, checked by a test in each service

**Given** the compose stack is running
**When** the `e2e-tests` suite emits records at the mock sources, calls `POST /syncs`, and polls `GET /syncs/{id}` until `COMPLETE`
**Then** the new transactions are returned by `GET /transactions`

**Given** the suite fails one source through the admin endpoint and requests a sync
**When** the sync ends
**Then** it is `PARTIAL`, the failed source is `FAILED` with a `failureReason`, and the other sources' new transactions are visible

**Given** `docs/openapi`
**When** the build runs
**Then** it holds the committed description for `ingestion-service`, generated by springdoc and checked by a test, with `POST /syncs` and `GET /syncs/{id}`, the `API-Version` header, and the `202`, `403`, `404` and `429` responses
**And** it states that `COMPLETE` means ingested and published, not necessarily categorised

**Given** the README
**When** I read its sync section
**Then** it gives working calls for both endpoints on the ingestion host port and explains the statuses, the single in-flight sync and the cooldown

## Epic 7: Traceable and submission-ready

An operator follows one transaction through a single trace across the pipeline. A reviewer on a clean machine follows the README from clone to categorised transactions and correct aggregates, and finds the data-protection section, the AWS target and the named next extensions in the docs.

This epic is also the hardening buffer. If days run short, the additional ADRs of Story 7.2 shrink first; the data-protection document and Story 7.3 are not cut. Terraform has no story and stays out unless time remains after Story 7.3. Sending the submission email and setting the repository's visibility are done by the author after Story 7.3.

### Story 7.1: An operator follows one transaction in a single trace

As an operator,
I want to follow one transaction through the whole pipeline in one trace,
So that I can see where time goes and where a transaction stopped.

**Covers:** FR34; NFR5; AD-14

**Acceptance Criteria:**

**Given** the compose stack is running
**When** a transaction is ingested and I look up its trace in the OTLP backend
**Then** one trace contains the source fetch, the store with its outbox write, the relay's publish, the categoriser's consume and produce, and both `query-api` projections

**Given** the relay runs outside the ingest span
**When** it publishes an event
**Then** it sets the `traceparent` stored on the outbox row as the record header, and both listeners continue that trace with observation enabled

**Given** the spine's open question on the relay's own span
**When** this story completes
**Then** the relay's span is linked to the ingest trace in the backend, or the fallback is in place (spans linked by `eventId`), and the outcome is recorded

**Given** the `e2e-tests` suite
**When** it ingests a transaction and queries the backend for the trace
**Then** it finds spans from `ingestion-service`, `categoriser-service` and `query-api` under one trace id

**Given** the demo data's descriptions, card references and user names
**When** the suite scans the exported spans and the logs of every service container after a full run
**Then** none of those values appears
**And** span attributes and log fields carry only `transactionId`, `customerId`, `syncId`, `source`, `eventId` and category codes

**Given** the README
**When** I read its observability section
**Then** it says where to open traces and metrics, how to find a transaction's trace, and where each service's health endpoints are, with addresses that work as written

### Story 7.2: The docs tell the production story

As a reviewer preparing interview questions,
I want the documentation to state how this design would run in production and what comes next,
So that I can judge the engineering thinking beyond what was built.

**Covers:** NFR10, NFR14, NFR15

**Acceptance Criteria:**

**Given** `docs/data-protection.md`
**When** I read it
**Then** it states that all data is synthetic; that POPIA applies in production; data minimisation; that retention is policy-driven, with financial records typically kept five years; encryption in transit and at rest on the AWS target; and that access is limited to the owning customer
**And** it names retention jobs, erasure and export endpoints and field-level encryption as production work that was not built

**Given** the design documentation
**When** I read the AWS target
**Then** it maps Kafka to MSK with replication factor 3 and `min.insync.replicas` 2, PostgreSQL to RDS, each deployable to an ECS service, and the two host ports to an Application Load Balancer routing `/syncs` to `ingestion-service` and all other paths to `query-api`
**And** it states that `acks=all` and the idempotent producer apply in every environment and that compose runs one broker

**Given** the design documentation
**When** I read the next steps
**Then** it names a fraud or rules engine as the next consumer of `txagg.transaction.categorised.v1`, and per-customer merchant rules in the slot ahead of the global rules
**And** it names Debezium as the production relay, running more than one ingestion instance, re-categorisation after a ruleset change, dead-letter redrive, removing an override, and a trigram index for search

**Given** `docs/c4` and `docs/adr`
**When** I compare them with the built system
**Then** the diagrams and records match it, and any that drifted are corrected

**Given** the decisions made during planning and build that had a rejected alternative
**When** I read `docs/adr`
**Then** each has a record in the existing format and is listed in the index: JDBC over JPA, the overall sync status model, choosing the MCC strategy by the presence of an `mcc`, and the search technique

**Given** `docs/openapi`
**When** I open it
**Then** it holds one committed description for each public service, and both check tests pass

### Story 7.3: A reviewer goes from clone to a working system by the README alone

As a reviewer,
I want to build, run and test the project by following the README,
So that I can assess the submission without asking the author anything.

**Covers:** FR39; NFR1, NFR4, NFR7, NFR13, NFR16, NFR18; AD-15

**Acceptance Criteria:**

**Given** the README
**When** I read it top to bottom
**Then** it covers prerequisites with the memory Docker needs and the first-build time to expect, the one-command start, links to both Swagger UIs, the build and test commands in the spine's build order, the two host ports, and links to the C4 diagrams, ADRs, OpenAPI descriptions and data-protection document

**Given** the README walkthrough
**When** I follow it
**Then** I obtain a token from the local Keycloak, list transactions from all four sources, read the taxonomy, read each aggregate, override a category and see the aggregates change, request a sync and follow it, fail one source and see the others keep flowing, and stop the categoriser and see new transactions appear as awaiting categorisation
**And** a step whose feature was trimmed under the schedule rule is left out of the README and of the walkthrough test, and named under known limitations

**Given** a machine with Docker and no JDK, and a fresh clone
**When** the walkthrough is rehearsed with every command copied from the README
**Then** every command works as written, and the first authenticated call returns transactions within minutes of `docker compose up`

**Given** the `e2e-tests` suite
**When** it runs
**Then** a walkthrough test performs the same steps as the README, in the same order, and passes

**Given** the README's build and test commands
**When** I run them on a fresh clone
**Then** they pass

**Given** the default branch on GitHub
**When** the Actions workflow runs
**Then** build, every test stage, image build and the secret scan pass

**Given** the spec's success signal and the success criterion of each capability `CAP-1` to `CAP-12`
**When** each is checked against the running system
**Then** each is met, or its shortfall is stated in a known-limitations section of the README

**Given** the known issues recorded by earlier stories
**When** this story completes
**Then** each is closed or listed under known limitations

**Given** the repository history and working tree
**When** the secret scan runs over them
**Then** it finds no secret, and the realm users are documented as synthetic demo fixtures
