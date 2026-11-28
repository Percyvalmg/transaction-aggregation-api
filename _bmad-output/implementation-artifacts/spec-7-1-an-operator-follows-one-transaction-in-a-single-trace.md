---
title: 'Story 7.1: An operator follows one transaction in a single trace'
type: 'feature'
created: '2026-11-27'
status: 'done'
route: 'dispatch'
baseline_commit: '1b386d5ca7de1904ded8865c3251759ece411012'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-7-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The trace breaks at Kafka: no producer or listener has observation enabled, the source fetch and the store are not spans, and the relay has no span in the stored trace. Nothing proves traces reach the backend or that no personal data reaches spans and logs (README CAP-11 shortfall).

**Approach:** Make each ingestion unit (one source, one customer, one poll) a trace root with fetch and store child spans; have the relay open its publish span as a child of the `traceparent` stored on the outbox row and send that span's context as the record header; enable observation on every listener and on the categoriser's producer. An e2e test finds one trace holding spans of all three services, then scans the trace backend's spans and every service container's logs for the demo's personal data. The story also adds the outbox and dead-letter metrics the epic lists, with Grafana panels.

## Boundaries & Constraints

**Always:**
- Story 7.1 of `epics.md` is the acceptance source; AD-14 (allowed telemetry fields) governs.
- Decision (2026-11-27): one trace per ingestion unit (one source, one customer, one poll), not per round; it holds that unit's new transactions. Each transaction's trace contains: source fetch (HTTP client span per page), store with outbox write, relay publish, categoriser consume and produce, `query-api` ingested and categorised projections.
- The relay's publish span is a child of the stored `traceparent`, so the relay span is linked in the backend (the spine's open question is answered "linked"; the `eventId` fallback is not built). The outcome is recorded in the spine's open-questions table.
- Span attributes and log fields carry only `transactionId`, `customerId`, `syncId`, `source`, `eventId`, category codes and the framework's own non-personal fields (method, status, URI template, messaging system/destination). Listener spans carry `transactionId` and `eventId` so a transaction's trace can be found.
- Decision (2026-11-27): the story includes metrics, tags limited to AD-14 fields: `ingestion-service` gauges of pending outbox rows, parked rows and the oldest pending row's age, and a counter of relay publishes by outcome; `categoriser-service` and `query-api` counters of retried and dead-lettered records (tags: service's topic, no record data). Each gets a panel on the existing Grafana dashboards (`infra/grafana/dashboards`), and the README metric table lists them.
- The `syncId` MDC + key-value duplicate that makes Logback drop sync log lines is fixed, so the log scan sees every line.
- README: an observability section (Grafana and Tempo addresses, how to find one transaction's trace, each service's liveness/readiness URL) whose addresses work as written; the "One trace per transaction" limitation is removed and CAP-11 is marked met.

**Never:** No new service or backend; no OTLP log export; no span attribute holding a description, name, card reference or search text; no change to event schemas or topics; no edit of applied migrations; no `sprint-status.yaml` edit; no git commit, push or PR.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|---|---|---|---|
| Happy path | one record emitted at the mock, polled, categorised, projected | one trace id holds fetch, store, relay publish, categoriser consume + produce, both projections; services ingestion, categoriser, query-api | N/A |
| Find by transaction | the transaction's `id` from `GET /transactions` | Tempo search on its `transactionId` attribute returns that trace | test polls until found or times out with the services seen |
| Relay outside the ingest span | relay batch runs on its own scheduler | the record header is the relay span's context, in the stored trace | row without `traceparent`: published with a new trace, logged by `eventId` |
| Categoriser outage | categoriser stopped, then started | the consume span still joins the stored trace when it catches up | N/A |
| Metrics | rows pending in the outbox; a poison record dead-lettered | pending/oldest-age gauges reflect it within one export step; dead-letter counter rises by one | N/A |
| Personal data | full e2e run | no demo description, card ref (`XXXX-…`, `****…`), username, first/last name or display name in any exported span of the run or in any service container log | failure names the value's kind and where, never the value |

</frozen-after-approval>

## Code Map

- `ingestion-service/.../adapter/in/scheduler/PollScheduler.java:66-72` -- `pollObserved` wraps a whole round (one source, all customers); per-unit observation goes where units are run (`application` must stay free of Micrometer: put it in the adapter/config layer that iterates units, or pass an observing runner in).
- `ingestion-service/.../adapter/out/source/*TransactionSource.java` (card at lines 66-75) -- build `RestClient` with `RestClient.builder()`, so no client span; switch to Boot's auto-configured `RestClient.Builder` (cloned) keeping current timeouts.
- `ingestion-service/.../adapter/out/persistence/JdbcIngestionStore.java:49,98,145-151` + `Traceparent.java` -- store a page inside a `txagg.ingestion.store` observation so the captured `traceparent` names the store span.
- `ingestion-service/.../adapter/out/messaging/KafkaOutboxRelay.java:168,207-218` -- per row: extract the stored context, start the relay publish span as its child, set the header from that span; outbox template stays without Kafka observation so nothing overwrites the header.
- `categoriser-service/.../config/CategorisedEventsConfig.java:67-71,84-93,133-139`, `TransactionIngestedListener.java:64` -- listener observation on (`spring.kafka.listener.observation-enabled: true`); categorised and dead-letter templates `setObservationEnabled(true)`; tag `transactionId`, `eventId` on the consume span.
- `query-api/.../adapter/in/kafka/ReadModelListener.java:43,48`, `config/ReadModelConfig.java:109-120` -- same for both projections and its dead-letter templates.
- `ingestion-service/.../adapter/in/scheduler/SyncWorkers.java:53-60` -- `syncId` set in MDC and as key-value: keep one.
- `e2e-tests/src/test/java/com/percyvalmasuku/txagg/e2e/` -- reuse `Stack` (`grafana()`, `compose(...)`), `Keycloak.userToken`, `MockSources.emit`/`emitted`, `QueryApi.allTransactions`, `Prometheus` (pattern for a new `Tempo` helper via `/api/datasources/proxy/uid/tempo/api/search` and `/api/traces/{id}`).
- Personal-data sources for the scan: `mock-sources/.../CardRecordFactory.java:19-30,61`, `EftRecordFactory:33-43`, `PosRecordFactory:36-43`, `CashVoucherRecordFactory:24-31`; `infra/keycloak/txagg-realm.json:75-122`; `contracts/src/main/resources/fixtures/demo-customers.json`.
- Metrics: outbox columns `published_at` (null = pending), `failed_at` (parked; `V3__outbox_parking.sql`), `occurred_at`; follow `MicrometerIngestionMetrics` (meters registered at zero, ids-only tags). Categoriser `CategorisedEventsConfig.java:90-116` (`DeadLetterPublishingRecoverer`, `DefaultErrorHandler`, `setBackOffFunction`) and query-api `ReadModelConfig` for retry listeners / recoverer hooks. Dashboards: `infra/grafana/dashboards/txagg-ingestion.json`, `txagg-kafka.json` (edit the JSON; Prometheus names gain `_total`, gauges as-is).
- Docs: `README.md` (limitations 332-337, CAP-11 row, new observability section near "What to observe"), spine open-questions table (`ARCHITECTURE-SPINE.md:355`), `deferred-work.md` items on traces.

## Tasks & Acceptance

**Execution:**
- [x] Ingestion: per-unit root observation, instrumented source clients, store observation -- the trace's first half
- [x] `KafkaOutboxRelay` -- publish span as child of the stored context; header from it -- the relay link
- [x] Categoriser + query-api: listener and producer observation, `transactionId`/`eventId` on consume spans -- the trace's second half
- [x] `SyncWorkers` -- one `syncId` -- lossless logs
- [x] Metrics: outbox gauges + relay counter (ingestion), retry + dead-letter counters (categoriser, query-api); unit tests on the meters; panels on the two dashboards; README metric table rows
- [x] Unit/IT: relay test that the header carries the stored trace id with the relay span as parent; per-service IT that a consumed record with a `traceparent` header continues that trace id (in-memory span exporter)
- [x] e2e: `TraceE2EIT` (matrix rows 1–4) and `PersonalDataE2EIT` (row 5, scanning spans fetched from Tempo for the run's traces and `docker compose logs` of ingestion, categoriser, query-api and mock-sources)
- [x] Docs: README observability section, limitation removed, CAP-11 met; spine open question answered; deferred trace items closed

**Acceptance Criteria:**
- Given the e2e stack, when `./mvnw -Pe2e -pl e2e-tests -am verify` runs, then `TraceE2EIT` and `PersonalDataE2EIT` pass with the other e2e tests.
- Given the e2e stack, when a poison record is dead-lettered (existing e2e or IT path), then the dead-letter counter is readable through Grafana's Prometheus proxy.
- Given every README observability address, when run against the stack as written, then each answers.
- Given the full build, when `./mvnw -B verify` runs, then all tests pass and `scripts/sonar-check.sh` reports 0 issues.

## Implementation Notes

**Review patches (triage rows 1–11).**
(1) `MicrometerOutboxMetrics` reads pending/oldest with `published_at is null and failed_at is null` (the `outbox_pending_ix` predicate) and parked rows in a second statement through a new partial index `outbox_parked_ix` (`V6__outbox_parked_index.sql`, asserted in `MigrationsIT`); it is built from the `DataSource` with a `JdbcTemplate` query timeout of 2 s (`READ_TIMEOUT`), so a slow or hung database reports NaN instead of holding the export thread; a clock that steps back takes a new snapshot (unit test added).
(2) An `ObservationFilter` would come too late: Micrometer Tracing records the exception on the span in `onError`, before any filter runs at stop. Instead each service (`ingestion-service`, `categoriser-service`, `query-api`) replaces Boot's `SpanExporters` with one wrapping every exporter in `ExceptionTypeOnlySpanExporter`: `exception` events keep only `exception.type` (no message, no stack trace), and an error status that came with an exception is described by the type's simple name, as `RelaySpans` does; metric `error` tags keep the original type. Unit-tested per service through a real failing observation.
(3) Confirmed: with an observation or OTel span current, the unit span had a parent. `PollUnitObservation` now also runs the unit with `Context.root()` current; `PollUnitObservationTest` covers both cases; `TraceE2EIT` asserts the unit span has no parent.
(4) `TraceE2EIT.Trace` pairs spans by `parentSpanId`: unit root → fetch (CLIENT, child of the unit) → `mock-sources` server span (child of a fetch); unit → `store page` → every relay span of the transaction; categoriser consume child of a relay span; produce child of such a consume; ingested projection child of a relay span; categorised projection child of a categoriser produce. Lists, not `findFirst`, so resends pair correctly.
(5) `PersonalDataE2EIT` searches Tempo window by window, halving any window whose search returns the limit (fails if one second holds the limit); every forbidden value is also matched URL-encoded (`+` and `%20`) and JSON-escaped (also `\/`); every Prometheus label value (Grafana proxy `/api/v1/labels`, `/api/v1/label/<name>/values`) is scanned. Messages name kind and place only.
(6) `OutboxRelayIT` asserts the context's meters against real rows: pending gauge = pending rows and oldest age > 0 with the broker paused, `failed` +5 on the rolled-back batch, `published` unchanged then risen after recovery, gauges back to 0; `parked` = 1 (pending 2) after parking.
(7) `CategorisedEventsConfigTest` runs `categoriserErrorHandler` on a stub producer factory (`MockProducer`) through one transient failure and one poison record: retried = 1, dead-lettered = 1, one dead-letter send.
(8) `PipelineMetricsE2EIT` waits for both dead-letter series before the baseline and compares per series: a new series (restarted instance) or a fallen value (reset) counts from 0.
(9) Ingestion dashboard: "Scheduled tasks p95" description fixed and narrowed to half width; new panel "Ingestion unit and store p95" (`txagg_ingestion_unit_milliseconds_bucket`, `txagg_ingestion_store_milliseconds_bucket` by source). The running stack exported only a `+Inf` bucket for these timers, so `ingestion-service` now enables `percentiles-histogram` for `txagg.ingestion.unit`, `txagg.ingestion.store` and `tasks.scheduled.execution`.
(10) README walkthrough emits one CARD record for `demo-spaza` at a unique time (2026-01-01 00:MM:SS UTC), finds its id by that date and time, searches Tempo over the last hour; the trace really holds `mock-sources` (its server span, now asserted by `TraceE2EIT`), so it stays named. Run as written on a fresh demo stack: id found after the 45 s wait; Tempo's search returned the trace about a minute later (README now says to rerun the `TRACE=` line).
(11) The `failed` outcome's re-count of already-acknowledged rows is stated in the meter description, the class Javadoc and the README metric row.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|---|---|---|---|---|
| 1 | blind+edge | Outbox gauge query: `where published_at is null` misses partial index `outbox_pending_ix` (`... and failed_at is null`); no query timeout; `synchronized snapshot()` runs on the meter-export thread, so a hung DB stalls all OTLP metric export; clock stepping back keeps a stale snapshot | medium | `MicrometerOutboxMetrics.java:117-137`, `V3__outbox_parking.sql:17` | patch |
| 2 | edge | Unit/store/client/listener observations that end in error export the exception message as a span event; messages (RestClient bodies, SQL detail, deserialiser text) may hold record data (AD-14) | medium | Only `RelaySpans`/`RelayScheduler` reduce failures to the type | patch |
| 3 | edge+blind | `PollUnitObservation` sets `parentObservation(null)`, but the registry/tracer may still parent the unit on the current observation/OTel span (Spring's `@Scheduled` observation), merging a round's units into one trace; no test asserts the unit span is a root | medium | `PollUnitObservation.observe`; `TraceE2EIT` never checks the root | patch |
| 4 | blind+edge+vgap | `TraceE2EIT` checks presence, not the chain: fetch = any ingestion CLIENT span; store not matched by identity; produce/categorised projection parents unchecked; `findFirst` relay/consume flaky when a row is resent | medium | `TraceE2EIT.Trace` | patch |
| 5 | blind+edge | `PersonalDataE2EIT` silently stops at 500 traces; matches only raw values (not URL-encoded/JSON-escaped); metric labels never scanned though AD-14 covers metric tags | medium | `Tempo.search(..., TRACES)`, `scan()` | patch |
| 6 | vgap+blind+edge | Outbox gauge SQL and relay `published`/`failed` outcomes never checked against a real DB/relay; matrix row "gauges reflect pending rows" unproven | medium | Only `MicrometerOutboxMetricsTest` (fake supplier) | patch |
| 7 | vgap | Categoriser retried counter not exercised through `categoriserErrorHandler` (query-api twin is) | low | `CategorisedEventsConfigTest` | patch |
| 8 | edge | `PipelineMetricsE2EIT` reads the dead-letter baseline before the series exists, and a restart (TraceE2EIT stops the categoriser) resets the raw sum | low | baseline via raw `sum` | patch |
| 9 | edge | Ingestion dashboard "Scheduled tasks p95" description still says "Poll rounds" after the round observation was removed; no panel for the new unit/store timers | low | `txagg-ingestion.json:948-967` | patch |
| 10 | blind | README trace walkthrough: `limit=1` returns newest by transaction date, not ingestion, so with a 24 h window the trace may be gone; it claims mock-sources appears in the trace, untested | low | README Observability section | patch |
| 11 | edge | Relay `failed` outcome counts a rolled-back batch's rows the broker had already acked; they count as published again on resend | low | `KafkaOutboxRelay.publishBatch` | patch (document in meter description + README row) |
| 12 | vgap+blind | No regression test for the `syncId` log-drop fix | low | needs an ECS-format log capture harness | defer |
| 13 | vgap | POS and cash-voucher fetch spans not checked e2e | low | same wiring as card/EFT, which are checked | defer |
| 14 | blind | Every unit (even empty) is a root trace: Tempo volume; no sampling stance | low | 4 sources × customers × poll interval | defer |
| 15 | blind | Dead-letter record's `traceparent` (copied original vs injected) untested | low | `DeadLetterPublishingRecoverer` + observed template | defer |
| 16 | blind | Poison record whose dead-letter publish fails is redelivered uncounted | low | `failedDelivery` skips poison | defer |
| 17 | blind | `ListenerRecordMetrics` duplicated in categoriser and query-api | low | Services share only `contracts` (schemas); per-service copy is the existing pattern | reject |
| 18 | blind | Dashboard JSON missing from the reviewed diff | false | Excluded from the review copy on purpose; checked in triage (row 9) | reject |
| 19 | blind | Spec contradicts diff (`sprint-status.yaml` edit, unchecked tasks, empty logs) | false | Status sync is the workflow's, not the implementation's; tasks ticked; this log | reject |

## Design Notes

Why the relay opens its own child span instead of enabling observation on the outbox template: the template's sender propagator injects the context current at send time (the relay's batch span, its own trace) and replaces the stored header, which splits the trace. Extracting the stored context and making a child span keeps one trace id and gives the relay a span in it.

## Verification

**Commands:**
- `./mvnw -B package` then `docker compose build` -- expected: BUILD SUCCESS, images built
- `./mvnw -B verify -DskipUnitTests=true` -- expected: BUILD SUCCESS
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up --detach --wait && ./mvnw -B -Pe2e -pl e2e-tests -am verify -DskipUnitTests=true` -- expected: BUILD SUCCESS
- `JAVA_HOME=$(/usr/libexec/java_home -v 25) scripts/sonar-check.sh` -- expected: 0 issues
