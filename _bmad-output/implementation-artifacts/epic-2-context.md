# Epic 2 Context: All four sources, isolated from each other

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

A customer sees transactions from card, EFT, cash voucher and point of sale in one list. A failing or hung source cannot stop or delay the others and recovers on its own with no manual step, and an operator can tell which source is unhealthy from per-source metrics rather than logs. This epic adds the three remaining sources onto the Epic 1 ingestion spine without changing it, then wraps every adapter in its own resilience and proves isolation end to end. Budget: 1.5 days, done by midday 2026-11-21. It can run alongside Stories 3.1 to 3.3 (lane B) because it touches only `mock-sources` and `ingestion-service`.

## Stories

- Story 2.1: EFT and bank-transfer transactions flow
- Story 2.2: Cash-voucher transactions flow
- Story 2.3: Point-of-sale transactions flow
- Story 2.4: A failing source cannot hurt the others
- Story 2.5: An operator sees outcomes per source, and isolation is proven end to end

## Requirements & Constraints

- `mock-sources` serves `EFT`, `CASH_VOUCHER` and `POS` exactly as their OpenAPI descriptions in `contracts` fix them (path, payload shape, pagination scheme, customer parameter, timestamp zone, how direction is expressed). Each differs from every other source in shape and pagination. A test checks responses against the description.
- Each source returns a customer's records in arrival order. Following pagination to the end yields every record once. Transaction ids are unique across all customers of that source.
- Mock data is synthetic, uses only demo-fixture customer ids, and has no full card number. It must be categorisable by the seeded rules: EFT covers payroll, rent, tax and own-account transfers; cash voucher covers purchases and redemptions; POS includes settlement credits that map to sales revenue.
- Normalisation: positive `amount`, `currency`, `CREDIT`/`DEBIT` derived from the source's own direction convention, `transactedAt` converted from the source's zone to UTC. `mcc` and `maskedCardRef` are null for EFT and cash voucher. For POS they are null unless the description supplies them, and a card reference is always masked `****1234`.
- Exactly one canonical transaction per `(source, source_txn_id)` however often data is re-ingested. New sources need no migration: cursor rows per `(source, customer_id)` are inserted on first use.
- Mock admin endpoint, per source: set added latency, a hang and an error rate, read current settings, reset. Other sources stay normal. It is published on a host port, needs no token, and is documented as a test and demo control over synthetic data.
- Isolation: with one source failing or hung, the other three keep being ingested, published and served. A failed or rejected call leaves that source's cursor unchanged and stores no partial page. After reset and the breaker's wait period, the breaker goes half-open then closed by itself, and the next poll ingests everything that arrived during the failure, exactly once. A transient page-fetch failure is retried without duplicating anything.
- Metrics: a counter of ingestion units tagged `source` and `outcome` (`success`, `failure`, `rejected`), a records-ingested counter by `source`, and a normalisation-rejected counter by `source`. Per-instance circuit breaker and bulkhead metrics go through Micrometer. All are exported over OTLP. Tags hold only `source`, `outcome` and instance names: no customer id, description or card reference.
- README gains a sources section: how to fail and heal a source with the admin endpoint and what to observe, with commands that work as written. After start-up, a demo customer's list contains all four sources.

## Technical Decisions

- **Port stays fixed:** one `TransactionSource` port (fetch a page for a customer from a cursor, return canonical candidates and the next cursor), already designed against all four pagination schemes. New adapters must not change the port, the ingestion use case or other adapters. If the port must change, record the change and the reason in the story.
- **One adapter per source:** each in its own package under `adapter.out.source`, with its own HTTP client and its own connect and response timeouts. The adapter owns the format-to-canonical mapping and derives the opaque cursor from the source's position. Cursors follow arrival sequence, never transaction time, and only move forward.
- **Resilience4j (`resilience4j-spring-boot4` 2.4.0):** each adapter gets its own named circuit breaker and bulkhead, configured in application properties. Never share an instance or thread pool across sources. Retry applies only to the idempotent page fetch. Annotations only on classes under `adapter.out`, and the ArchUnit test enforces this. `domain` and `application` import no Resilience4j.
- **Proxy gotchas:** annotations need `spring-boot-starter-aspectj`. They apply only when the annotated method is called from another bean, and proxied state must be read through a method, not a field.
- **Independent executions:** the scheduler polls each source on its own execution, so a hung source can neither delay nor skip another's poll. The unit of work (one source, one customer, from its cursor, under the cursor lease) is unchanged. Each page still commits its transactions, outbox rows and cursor advance together.
- **Spike-validated behaviour:** a short read timeout fails fast. A breaker opens for one named instance only. A bulkhead caps concurrency for one instance only. `@Retry` succeeds on a later attempt alongside `@CircuitBreaker` and `@Bulkhead`.
- **Observability:** Micrometer metrics exported over OTLP (`grafana/otel-lgtm` backend in compose). Logs and span attributes follow the same no-personal-data rule as metric tags.
- **Tests:** each adapter's contract test runs against the packaged `mock-sources` image, never a stub, within the build order Epic 1 set up. Unit tests end in `Test`; integration tests end in `IT` and use the compose images and the shared PostgreSQL init script. The isolation proof lives in `e2e-tests` (Maven profile `e2e`, against a running stack with the generator off via `compose.e2e.yaml`). It fails sources through the admin endpoint and may shell out to `docker compose stop`/`start`.
- **Conventions carried over:** `BigDecimal` money and no floating point, an injected `Clock`, config as environment variables bound to `txagg.*` and documented in `.env.example`, and hexagonal packages under `com.percyvalmasuku.txagg.ingestion` (`mocks` for `mock-sources`).

## Cross-Story Dependencies

- Stories 2.1 to 2.3 are independent and can be built in parallel. Each adds one mock source, its data and its adapter onto the Epic 1 port, scheduler, cursor table and outbox.
- Story 2.4 needs all four adapters in place to apply per-adapter resilience and to show one source's breaker opening while the other three stay closed. It also owns the mock's failure-injection admin controls. Those sit beside the emit endpoint Epic 1 built for late arrivals.
- Story 2.5 builds on 2.4's admin endpoint and named instances for its metrics and the end-to-end isolation and recovery test. It closes the epic with the README section and the all-four-sources check.
- All four sources share one mock process, so "a source is down" means a failure injected on that source's endpoints, not a stopped container.
- Later epics rely on: realistic multi-source mock data for categorisation (Epic 3, which also asserts demo transactions land in several categories); per-source ingestion and isolation for on-demand sync (Epic 6, which reports per-source status and reuses the same unit of work); and per-source metrics and spans for the single-trace work (Epic 7).
