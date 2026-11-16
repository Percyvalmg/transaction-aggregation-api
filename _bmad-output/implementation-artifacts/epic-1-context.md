# Epic 1 Context: Card transactions reach an authenticated API

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

A reviewer runs `docker compose up`, obtains a token from the local Keycloak, and lists their own card transactions, shown as awaiting categorisation. This epic makes the whole pipeline spine live end to end (platform and contracts, card mock and adapter, scheduled idempotent ingestion, outbox and relay, read model, authentication, tenancy, versioning, problem-details errors, health, JSON logs, CI), so every later epic extends a working slice instead of building a new one. Budget: 3 days, done by end of 2026-11-19; checkpoint at end of 2026-11-18: if compose is not green, adjust compose only, record a known issue and move on.

## Stories

- Story 1.1: System starts with one command
- Story 1.2: Source contracts and the card mock
- Story 1.3: Source records are stored once each, whatever the source
- Story 1.4: Card transactions are collected on a schedule
- Story 1.5: Every stored transaction is published, and nothing else
- Story 1.6: Ingested transactions appear in the read model
- Story 1.7: A customer lists their own transactions with a token
- Story 1.8: The reviewer walkthrough passes end to end

## Requirements & Constraints

- One command on a clean machine with Docker and no JDK builds and starts everything healthy: PostgreSQL, Kafka (KRaft, one broker), Apicurio Registry, Keycloak, OTLP backend, `mock-sources`, the three services.
- Each source record becomes one canonical transaction: UTC time, `CREDIT`/`DEBIT` direction, positive amount. Re-ingesting any number of times leaves exactly one per `(source, sourceTxnId)` with an id that never changes.
- Polling runs for every registered customer from a per-`(source, customer)` cursor that follows arrival order, so new and late records appear with no request made.
- Stored transactions and published events cannot drift: broker outage or a kill between store and publish still ends with every stored transaction published and no event for an unstored one. Delivery is at-least-once; consumers are idempotent.
- A transaction is visible as soon as it is ingested, with status `PENDING` and no category; never shown as "Uncategorised".
- Transaction list: keyset pagination (`cursor`, `limit`; default 50, max 200), ordered by `transactedAt` then `id`, both descending; stable when rows arrive between pages.
- Every endpoint needs a valid token except liveness, readiness and (public services) the API description and Swagger UI. The customer id comes only from the token's `customer_id` claim; another customer's resource is `404`.
- API version travels in the `API-Version` header: absent means 1, unsupported is `400`, paths carry no version.
- Errors are RFC 9457 problem details, including `401` and `403`. `type` is `urn:txagg:problem:<code>`, codes listed once in `docs/problem-types.md`; `detail` never repeats a caller-sent value.
- Money is `BigDecimal` plus ISO 4217 currency (`ZAR` default): `numeric(19,4)`, Avro `decimal(19,4)`, decimal string in JSON; no floating point. Time is stored in UTC, presented with the Africa/Johannesburg offset, and read from an injected `Clock`.
- No personal data in logs, spans or metric tags: only transaction, customer and event ids and source. No full card number anywhere; only `maskedCardRef` (`****1234`). All data synthetic.
- No secrets in the repository; configuration is environment variables bound to `txagg.*` properties, documented in `.env.example`.
- Liveness and readiness per service; readiness reflects database and Kafka. Logs are structured JSON.
- Test layers are built inside this epic: unit (`*Test`, no container), integration (`*IT`, Testcontainers with the compose images and the shared PostgreSQL init script, registry started with the global `BACKWARD` rule), contract, API (signed test tokens, no Keycloak), end to end.
- CI (GitHub Actions) and README use one build order: package and unit tests, then images, then integration, contract and API tests, then end to end.

## Technical Decisions

- **Modules:** one Maven reactor: `contracts`, `mock-sources`, `ingestion-service`, `categoriser-service`, `query-api`, `e2e-tests`. A service depends on `contracts` only; services share no code and talk only through Kafka. `contracts` holds only Avro schemas, topic constants, the shared Kafka client properties file, the taxonomy file, the four source OpenAPI descriptions and the demo customer fixture.
- **Platform ownership:** reactor `pom.xml`, root multi-stage `Dockerfile` (`MODULE` build argument, reactor compiled once), `compose.yaml`, `.env.example`, CI workflow, one PostgreSQL init script under `infra/postgres`, one Keycloak realm file under `infra/keycloak`.
- **Layering:** hexagonal packages under `com.percyvalmasuku.txagg.<service>`: `domain`, `application`, `adapter.in.{rest,kafka,scheduler}`, `adapter.out.{source,persistence,messaging}`, `config`. `domain` and `application` import no Spring Web, Spring Kafka, JDBC or Resilience4j. `query-api` read endpoints may call a persistence query class directly; writes go through `application`. ArchUnit enforces this per service, plus no `float`/`double` and no system-clock reads outside `config`.
- **Persistence:** plain JDBC (`JdbcClient`), no JPA. One PostgreSQL instance; one schema and role per service (`ingestion`, `categoriser`, `query`), no privilege on other schemas or `public`, no cross-schema SQL. Each service runs its own Flyway migrations with its own history table. The PostgreSQL volume mounts at `/var/lib/postgresql`.
- **Ingestion unit of work:** the only unit is "fetch one source for one customer from its cursor"; the scheduler calls it now and on-demand sync will later. The cursor row is claimed by a lease (`locked_until`, one conditional `UPDATE`, `txagg.ingestion.cursor-lease` default 2 minutes), extended per page, cleared at the end, expiring after a crash; a failed claim means the unit does not run. Cursors are opaque strings that only move forward.
- **Per-page transaction:** transaction rows (`ON CONFLICT DO NOTHING` on `(source, source_txn_id)`), their outbox rows and the cursor advance commit together. Canonical transactions are immutable. A record that cannot be normalised is skipped and counted; it never stalls a cursor.
- **Source port:** one `TransactionSource` port, designed against all four pagination schemes although only the card adapter is built. All four source OpenAPI descriptions are written before the mock or adapter. The card adapter lives in its own package with its own HTTP client and timeouts; circuit breaker, bulkhead and retries arrive in Epic 2. Its contract test runs against the packaged `mock-sources` image, never a stub.
- **Outbox and relay:** only the relay calls Kafka. It locks a batch with `FOR UPDATE SKIP LOCKED` ordered by id, sends, waits for every acknowledgement and marks rows published in one transaction. Defaults: `txagg.outbox.relay-interval` 1 s, `txagg.outbox.batch-size` 100. Each outbox row stores the ingest span's `traceparent`, set as a record header on send.
- **Events:** topic `txagg.transaction.ingested.v1`, declared by `ingestion-service` with `txagg.kafka.partitions` (default 3), replication factor 1 locally; broker auto-creation is off. Key is the customer id as a lower-case UUID string. Value is an Avro specific record in namespace `com.percyvalmasuku.txagg.contracts.events`, embedding `CanonicalTransaction` plus `eventId` and `occurredAt`, registered as `<topic>-value`. Every service imports the shared Kafka properties (`acks=all`, idempotence, `auto.offset.reset=earliest`) and overrides none. Every service and test JVM sets `org.apache.avro.SERIALIZABLE_PACKAGES` to the Avro namespace. The categorised event schema is not part of this epic.
- **Read model:** `query-api` consumes in group `txagg.query`. Ingested event with row absent inserts `PENDING`; with row present changes nothing. Every read-model change goes through one "apply transition" use case that locks the row and applies before-to-after in one transaction; later epics add rollups there. `business_date` is computed once, by one function, in zone `txagg.business-zone`. Undeserialisable or invalid records go to `<topic>.txagg.query.dlt` (declared by `query-api`); infrastructure failures retry with backoff without limit.
- **Security:** `query-api` is an OAuth2 resource server with `jwk-set-uri` (in-network Keycloak), `issuer-uri` (outside address, compared as a string) and `audiences=txagg-api`. It supplies its own authentication entry point and access-denied handler for problem bodies. `ingestion-service` is not a resource server until Epic 6. Realm `txagg`: audience mapper, `customer_id` user-attribute mapper, user-profile component with `unmanagedAttributePolicy=ENABLED`, synthetic users, a public client with direct access grants (demonstration only); `KC_HOSTNAME` fixed to the address clients use.
- **API versioning:** Spring Framework's built-in support (`spring.mvc.apiversion.use.header=API-Version`, `spring.mvc.apiversion.default=1`). The `query-api` OpenAPI description is generated by springdoc, committed under `docs/openapi` and checked by a test.
- **Demo data:** three demo customers, defined once in the `contracts` fixture. The ingestion customer registry is seeded only under the `demo` Spring profile (activated by compose); core migrations hold no demo data.
- **Other defaults:** poll interval `txagg.ingestion.poll-interval` 30 s; scheduler and the mock's background generator can be switched off by property for tests.
- **Build facts:** add `flyway-database-postgresql`; Testcontainers 2 renamed modules and packages (`testcontainers-postgresql`, `org.testcontainers.postgresql`); Kafka readiness needs a health indicator each service supplies. Not yet proven, confirm when first needed: ArchUnit on Java 25 classes, a `403` problem body, OTLP export to a backend.
- **Stack:** Java 25, Spring Boot 4.1.2, Maven 3.9.16 wrapper, PostgreSQL 18.7, Kafka 4.2.2, Avro 1.12.2, Apicurio Registry 3.3.4, Keycloak 26.8.2, springdoc-openapi 3.2.0, ArchUnit 1.5.1, Testcontainers 2.0.5, `grafana/otel-lgtm` 0.41.0.

## Cross-Story Dependencies

- Stories build in order: 1.1 skeleton, then 1.2 contracts and mock, 1.3 store and port (in-memory fakes, no HTTP), 1.4 card adapter and scheduler, 1.5 outbox and event, 1.6 projection, 1.7 API and realm, 1.8 end-to-end proof.
- Keycloak starts with no realm in 1.1; the realm import arrives in 1.7.
- The per-page transaction of 1.3 gains outbox rows in 1.5; the port and use case of 1.3 must stay unchanged through 1.4.
- Two architecture open questions close here, each with a fallback: contract tests against the packaged mock image inside the build order (1.4; fallback: build the image in a preceding step) and compose behaviour for volume path, start-up order and host-issued token accepted in-network (1.8; fallback: adjust compose only).
- `e2e-tests` starts in this epic: it runs under Maven profile `e2e` against an already running stack, with a compose override that switches the mock generator off. It also checks that the fixture, realm users, customer registry and mock data hold the same customer ids.
- Later epics rely on: the four source descriptions and the port (Epic 2), the single apply-transition use case (Epics 3 to 5), the mock's admin emit endpoint for late arrivals, and the shared security and problem-details pattern (Epic 6 repeats it in `ingestion-service`).
