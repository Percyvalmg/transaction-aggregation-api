- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Nothing automated checks that traces and metrics from each service reach the OTLP backend.
  evidence: Export is switched off in `PlatformIT` and `MockSourcesApplicationTest`; a misspelt property or wrong endpoint leaves CI green. Checked by hand in Story 1.1. Fits the end-to-end trace test of Story 7.1.
  status: partly closed by Story 7.3 (2026-11-21): metrics are read from the OTLP backend through Grafana by `SourceIsolationE2EIT` (ingestion units and breaker states), `SyncE2EIT` and `WalkthroughIT` step 7 (POS breaker state); traces stay open for Story 7.1 and are listed under the README's known limitations.
  resolution: Closed by Story 7.1 (2026-11-27): `TraceE2EIT` reads one transaction's trace from Tempo through Grafana (source fetch to both query-api projections), `PersonalDataE2EIT` scans the exported spans, `PipelineMetricsE2EIT` reads the outbox and dead-letter metrics.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: Kafka and the schema registry have no volume, so `docker compose down` loses topics, offsets and schemas while PostgreSQL keeps its rows.
  evidence: `compose.yaml` declares only `postgres-data`. Harmless while nothing is stored; Story 1.8 requires a restart on existing volumes, and the registry needs a persistent storage variant.
  resolution: Closed by Story 1.8. Kafka and Keycloak have named volumes; Apicurio Registry uses SQL storage in PostgreSQL (`registry` role and schema). CI restarts on existing volumes and checks topic, realm and schema survive.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-2-source-contracts-and-the-card-mock.md`
  summary: The CASH_VOUCHER description types `value` as a JSON number with `multipleOf: 0.01`, which a float-based validator may reject for valid amounts such as `19.99` (medium, unverified).
  evidence: Settle it in Story 2.2 by validating mock responses with values like `0.07` and `19.99` through the Atlassian validator; if they fail, drop `multipleOf` or switch to a pattern-checked decimal string.

- source_spec: `_bmad-output/implementation-artifacts/spec-1-3-source-records-are-stored-once-each-whatever-the-source.md`
  summary: No automated check that the packaged ingestion-service under compose registers the three fixture customers (demo seed found inside the Boot jar).
  evidence: Medium, unverified as a regression risk. MigrationsIT runs from exploded classes and SmokeIT checks only health; the Boot-jar scan was confirmed by a manual compose run on 2026-11-16. An e2e assertion on `ingestion.customer_registry` (or an ingestion e2e in Story 1.4/1.6) would settle it.
  resolution: Closed by Story 1.8. `DemoCustomersIT` reads `ingestion.customer_registry` of the running compose stack and compares it with the fixture, the realm and the mock.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-4-card-transactions-are-collected-on-a-schedule.md`
  summary: A card cursor ahead of the source (mock-sources restarted and re-seeded, so fewer records than the stored cursor position) silently skips the next records until the source grows past it (medium, unverified).
  evidence: `CardTransactionSource.fetchPage` returns an empty page when `content.size() <= position` and ignores `totalElements`. The card contract promises append-only arrival order, so only the in-memory mock breaks it on restart. Settle by restarting `mock-sources` under compose after a poll, emitting records, and checking whether they are stored; if not, give the mock persistent or restart-stable records, or detect `totalElements` below the cursor.
  resolution: Still open; recorded as a known issue in the README by Story 1.8 (`docker compose down -v` avoids it). The e2e suite starts on an empty volume, so it is not exercised there.

- source_spec: `_bmad-output/implementation-artifacts/spec-1-5-every-stored-transaction-is-published-and-nothing-else.md`
  summary: Prove that each service's `main` sets `org.apache.avro.SERIALIZABLE_PACKAGES`; tests start contexts without `main` and inherit the property from surefire/failsafe.
  evidence: Deleting the `setProperty` line in any `main` leaves every test green; a deployed consumer would then fail to instantiate `TransactionIngested`. Close it when the first consumer (Story 1.6 / Epic 3) lands, e.g. an e2e check against the running container.
  resolution: Partly closed by Story 1.8 for `query-api`, the first consumer: `WalkthroughIT` sees events deserialised into the read model of the packaged container. `ingestion-service` only serialises; `categoriser-service` has no consumer yet (Epic 3).
  status: closed by Story 7.3 (2026-11-21): all three `main` methods set the property, and `categoriser-service` and `query-api` now consume `TransactionIngested` in their packaged containers; `WalkthroughIT` steps 2 and 8 see their results on the running stack.

- source_spec: `_bmad-output/implementation-artifacts/spec-1-6-ingested-transactions-appear-in-the-read-model.md`
  summary: A non-default `txagg.business-zone` is never shown to reach the stored `business_date` (medium).
  evidence: `ReadModelPropertiesTest` checks binding only and every IT runs on the default zone; wiring a hard-coded Johannesburg zone into the listener passes every test. Close with an IT on another zone when a second zone becomes a requirement.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-6-ingested-transactions-appear-in-the-read-model.md`
  summary: After a registry restart, query-api dead-letters every not-yet-consumed record whose schema id it has not cached (registry answers 404) (medium).
  evidence: The compose registry keeps schemas in memory (see the Story 1.1 entry on missing Kafka/registry volumes) while Kafka keeps records; `ListenerFailures` rightly treats 404 as poison. Settle with persistent registry storage.
  resolution: Closed by Story 1.8. The registry keeps its schemas in PostgreSQL, so a registry restart keeps every schema id.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-6-ingested-transactions-appear-in-the-read-model.md`
  summary: When the dead-letter send fails (DLT with fewer partitions than the ingested topic, or registry down while an invalid event is dead-lettered), recovery repeats on every poll with no delay (medium).
  evidence: Poison records get `FixedBackOff(0, 0)` and the handler resets state on recovery failure, so the record is re-recovered at once; reached only by `TXAGG_KAFKA_PARTITIONS` drift between services or a registry outage during an invalid event. Needs a paced recovery-failure policy or a startup partition check.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-6-ingested-transactions-appear-in-the-read-model.md`
  summary: The shared `ErrorHandlingDeserializer` means a categoriser listener with Spring Kafka's default error handler would log and skip undeserialisable records instead of dead-lettering them (medium).
  evidence: `txagg-kafka.properties` now wraps the value deserializer for every service; categoriser-service has no listener yet. Epic 3 must give its listener the same DLT/retry handler as query-api (AD-6).
  status: closed by Story 7.3 (2026-11-21): checked; `CategorisedEventsConfig` gives the listener a `DefaultErrorHandler` with a `DeadLetterPublishingRecoverer` to `txagg.transaction.ingested.v1.txagg.categoriser.dlt` (Story 3.3).
- source_spec: `_bmad-output/implementation-artifacts/spec-1-5-every-stored-transaction-is-published-and-nothing-else.md`
  summary: `OutboxRelayIT.unreachableBrokerWithNoMetadataFailsTheBatchWithinTheSendTimeout` can hang the CI integration step (flaky; found in Story 1.8 CI run 44093166667, attempt 1).
  evidence: With `txagg.kafka.bootstrap-servers=localhost:9` the `txagg-ingestion-health` AdminClient rebootstraps in a tight loop (~15,000 "Rebootstrapping with Cluster(... localhost:9 ...)" log lines in 23 s); the job log went silent at 13:32:47 and the step ran 26+ min against a normal ~4.5 min until cancelled. Same code passed in runs 44087490481 and 44089899943. Fix candidates: give the health AdminClient `reconnect.backoff.ms`/`retry.backoff.ms` (or close it with a short timeout) so an unreachable broker neither floods logs nor blocks context close; add a JUnit `@Timeout` to the test so a hang fails fast.

## Deferred from: code review of epic-1-context (ingestion-service group) (2026-11-17)

- source_spec: `_bmad-output/implementation-artifacts/spec-1-5-every-stored-transaction-is-published-and-nothing-else.md`
  summary: No metrics for the ingestion pipeline: no gauge of pending outbox rows or oldest pending age, and no counters for stored, rejected or failed units, relay failures or lease losses (medium).
  evidence: `management.otlp.metrics` export is configured but nothing registers a meter. A stalled relay or poller shows up only as WARN log lines, and round totals only at DEBUG. Belongs with Epic 7 observability.
  status: partly closed by Story 2.5: `txagg.ingestion.units` (by source and outcome) and the records ingested/rejected counters exist; the outbox backlog gauge and relay counters stay open and are listed under the README's known limitations (Story 7.3).
  resolution: Closed by Story 7.1 (2026-11-27): `txagg.outbox.pending`, `txagg.outbox.parked`, `txagg.outbox.oldest.pending.age` gauges and `txagg.outbox.relay.publishes` (tag `outcome`); lease losses stay logged only.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-5-every-stored-transaction-is-published-and-nothing-else.md`
  summary: Published outbox rows are never deleted, so the `outbox` table grows without bound (medium over time).
  evidence: `V2__outbox.sql` has a partial index on pending rows only. No retention job exists and none is documented. Needs a retention window and a purge (scheduled delete of `published_at < now() - interval`).
- source_spec: `_bmad-output/implementation-artifacts/spec-1-3-source-records-are-stored-once-each-whatever-the-source.md`
  summary: A local timestamp in a DST overlap or gap is silently resolved (`LocalDateTime.atZone`), although the `CanonicalCandidate` javadoc says "read unambiguously" (medium, not reachable yet).
  evidence: `CanonicalCandidate.readInstant` line 163. The card adapter passes `localZone = null`, so Epic 1 never reaches this. The first source with local times (EFT/POS, Epic 2) will. Reject when `zone.getRules().getValidOffsets(ldt).size() != 1`, or document the chosen resolution.

## Deferred from: code review of epic-1-context (query-api group) (2026-11-17)

- source_spec: `_bmad-output/implementation-artifacts/spec-1-6-ingested-transactions-appear-in-the-read-model.md`
  summary: A partition held by unlimited retries is invisible: no retry counter, consumer-lag metric or health detail, and readiness stays UP (medium).
  evidence: `ReadModelConfig.unlimitedBackOff` retries for as long as it takes, by design (AD-6). Readiness checks only `db` and broker reachability, so a projection stuck for hours reports healthy. Belongs with Epic 7 observability: a lag gauge or a health contributor that degrades after N consecutive failures.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-7-a-customer-lists-their-own-transactions-with-a-token.md`
  summary: An encoded slash (`%2F`) in a path is refused by Tomcat with its own HTML 400 before the application runs, so it gets no problem body (low).
  evidence: Recorded only in the Story 1.7 Implementation Notes, not as a known issue. Fixing it needs Tomcat's `encodedSolidusHandling` (connector customiser) set to pass the request through to the firewall, which then answers `bad-request`.

## Deferred from: code review of epic-1-context (platform group) (2026-11-17)

- source_spec: `_bmad-output/implementation-artifacts/spec-1-1-system-starts-with-one-command.md`
  summary: The 384 MiB `mem_limit` per JVM service (with `-XX:MaxRAMPercentage=70`) is not backed by a measurement (medium if wrong, unverified).
  evidence: About 268 MiB heap leaves about 116 MiB for metaspace, threads, code cache and direct buffers of Spring Boot, Kafka clients, OTel and Avro. No RSS figure is recorded, and there is no `-XX:+ExitOnOutOfMemoryError`. Settle it with `docker stats` after the walkthrough plus a poll round, and record the peak RSS in the README memory table.
  status: partly closed by Story 7.3 (2026-11-21): measured in the README rehearsal (walkthrough with generator, sync, POS failure, categoriser restart; cgroup `memory.stat`): anonymous memory peaked at 363 MiB (`ingestion-service`, 278 `memory.events max`), 372 MiB (`query-api`) and 344 MiB (`categoriser-service`) of 384 MiB, with no OOM kill; the whole stack about 3.5 GB. The README states it. The headroom is thin and `-XX:+ExitOnOutOfMemoryError` is still absent, so it stays listed under known limitations.
- source_spec: `_bmad-output/implementation-artifacts/spec-1-8-the-reviewer-walkthrough-passes-end-to-end.md`
  summary: ARCHITECTURE-SPINE Open Questions row 2 (contract tests against the packaged mock image) is answered in CI but not marked closed.
  evidence: CI builds the images before "Integration and contract tests", and `CardSourceContractIT` runs on the mock image. Row 1 has a "Closed by Story 1.8" note and row 2 has none. This is a planning-document edit, so it was left out of the code fix.
  status: closed by Story 7.2 (2026-11-21): the spine's Open Questions row 2 now says it is closed, naming the CI step order and the four `*SourceContractIT` tests that run against the `mock-sources` image.

- source_spec: `_bmad-output/implementation-artifacts/spec-2-1-eft-and-bank-transfer-transactions-flow.md`
  summary: `*PropertiesTest` defaults tests bind a hand-copied map instead of the packaged `application.yaml`, so EFT/card/outbox/topic defaults are never really checked.
  evidence: `IngestionPropertiesTest.yaml()` (lines 25-37) duplicates the yaml; changing `txagg.ingestion.eft.response-timeout` in `application.yaml` passes every test. Fix cross-cutting: load the real file like `SharedKafkaPropertiesTest.flattened`.
- source_spec: `_bmad-output/implementation-artifacts/spec-2-2-cash-voucher-transactions-flow.md`
  summary: Source default timeouts (card, EFT, cash voucher) are asserted against a hand-copied map, not the packaged `application.yaml`.
  evidence: `IngestionPropertiesTest.defaults()` binds `yaml()`, a hand-written HashMap; changing `application.yaml` timeouts fails no test (compose fallbacks hide drift).
- source_spec: `_bmad-output/implementation-artifacts/spec-2-2-cash-voucher-transactions-flow.md`
  summary: After a mock-sources restart, global-sequence ids (`CV-%08d`, `EFT-%08d`) are reissued with different customers, so a new event can collide with another customer's stored `(source, source_txn_id)` and be silently dropped.
  evidence: Stores number ids from one source-wide sequence starting at 1 per process; per-customer cursors trail the global max, so reissued ids beyond a customer's cursor can match rows stored for other customers before the restart.

- source_spec: `_bmad-output/implementation-artifacts/spec-2-3-point-of-sale-transactions-flow.md`
  summary: After a mock-sources restart that loses emitted POS sales, a customer's stored POS cursor is unknown to the source, which answers 400 every round with no reset path.
  evidence: PosSaleStore refuses unknown startingAfter per pos.openapi.yaml; the in-memory mock forgets emitted sales on restart; documented in README known issues; same class as 2.2 cash-voucher id reissue.

## Deferred from: code review of epic-2-context (test group) (2026-11-18)

- source_spec: `_bmad-output/implementation-artifacts/spec-2-1-eft-and-bank-transfer-transactions-flow.md`
  summary: `IngestionPropertiesTest.yaml()` asserts a hand-copied map labelled "the defaults of `application.yaml`" and never reads the file, so a changed `txagg.ingestion.*` timeout default (e.g. `pos.response-timeout` 5s to 60s) ships untested.
  evidence: pre-existing from Epic 1 (card); Epic 2 extended it to EFT, cash-voucher and POS. Fix: load `application.yaml` via `YamlPropertySourceLoader` and bind from it.

## Deferred from: code review of story 6.1 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-6-1-a-customer-requests-a-sync-and-follows-it.md`
  summary: Start-up recovery fails every IN_PROGRESS sync, so a second ingestion instance would fail the first one's live syncs.
  evidence: JdbcSyncStore.failInProgress has no owner filter; only one instance runs today (compose).
- source_spec: `_bmad-output/implementation-artifacts/spec-6-1-a-customer-requests-a-sync-and-follows-it.md`
  summary: A sync source whose end cannot be written (DB outage) stays IN_PROGRESS until the service restarts; no max-age sweep exists.
  evidence: SyncWorkers.run logs and returns on a RuntimeException from RunSyncSource; RequestSync's dispatch-failure endSource can also throw after the job row is committed.
- source_spec: `_bmad-output/implementation-artifacts/spec-6-1-a-customer-requests-a-sync-and-follows-it.md`
  summary: POST /syncs has no per-customer dedup, rate limit or concurrency cap.
  evidence: each request creates rows and one virtual thread per source; concurrent syncs of one customer contend for the cursor and may TIMEOUT.
  status: closed by Story 6.2 (2026-11-20): one sync in flight per customer (unique partial index `sync_job_one_in_flight_ux`, V5) and a `txagg.sync.cooldown` (default 60s) answered with 429 and Retry-After. No global cap on concurrent syncs across customers.
- source_spec: `_bmad-output/implementation-artifacts/spec-6-1-a-customer-requests-a-sync-and-follows-it.md`
  summary: sync_job and sync_source_status have no retention.
  evidence: V4__sync.sql keeps rows indefinitely; no clean-up job.
- source_spec: `_bmad-output/implementation-artifacts/spec-6-1-a-customer-requests-a-sync-and-follows-it.md`
  summary: A database failure inside a sync unit is reported to the customer as SOURCE_UNAVAILABLE.
  evidence: SourceFailureReasons maps any non-timeout, non-rejected cause to SOURCE_UNAVAILABLE; a distinct code would change the API contract.

## Deferred from: code review of story 3.2 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-3-2-rules-decide-a-category-for-any-transaction.md`
  summary: The categoriser reads its ruleset once at start-up, so a running instance keeps stamping results with the old rules and version after a rules migration applied by a newer instance (rolling deploy) or an ad-hoc edit (medium).
  evidence: `CategorisationConfig.ruleset()` loads once; `raise_ruleset_version` raises the DB version on any change. Spine open question "how re-categorisation is triggered after a ruleset change" covers it; needs a reload or a version check per batch in Story 3.3 or later.
- source_spec: `_bmad-output/implementation-artifacts/spec-3-2-rules-decide-a-category-for-any-transaction.md`
  summary: No metric counts categorisation outcomes by strategy (MCC, KEYWORD, FALLBACK), so a rise in UNCATEGORISED or unmapped MCCs is invisible (medium).
  evidence: Only a start-up log of the loaded ruleset version exists. Belongs with Story 3.3's consumer and Epic 7 observability (category codes and strategy ids only, never descriptions).
  status: closed by Story 7.3 (2026-11-21): checked; `txagg.categoriser.categorised` counts every result tagged `strategy` (Story 3.3).

## Deferred from: code review of story 3.3 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-3-3-every-ingested-transaction-gets-a-categorised-event.md`
  summary: The registry client has no connect or read timeout, so a registry that accepts connections but never answers holds the categoriser (and query-api) inside `poll()` with no bound, and past `max.poll.interval.ms` the consumer is evicted from its group; the registry-outage ITs pause the registry and so prove the hold, not the retry classification (medium).
  evidence: Apicurio 3.3.4 `RegistryClientOptions` defaults `connectTimeoutMs`/`readIdleTimeoutMs` to -1 and the serde exposes no request-timeout key; `CategorisedEventIT` test 6 and query-api `ProjectionIT` both use `docker pause`. Settle by finding a supported timeout setting (or a client factory override) and an IT that refuses connections (network disconnect) rather than pausing.
- source_spec: `_bmad-output/implementation-artifacts/spec-3-3-every-ingested-transaction-gets-a-categorised-event.md`
  summary: When publishing a poison record to the dead-letter topic itself fails (DLT broker or registry down), the error handler re-runs the zero-back-off recovery on every poll, a tight loop until the outage ends (medium).
  evidence: The back-off function returns `FixedBackOff(0, 0)` for poison regardless of earlier recovery failures; query-api's `ReadModelConfig` has the same shape. Fix needs a back-off that grows after a failed recovery (or a recoverer that throws a retryable failure with its own pacing), in both services.
- source_spec: `_bmad-output/implementation-artifacts/spec-3-3-every-ingested-transaction-gets-a-categorised-event.md`
  summary: No metric or alert for dead-lettered records, retry attempts or a partition held by a permanent produce failure (such as an incompatible categorised schema on auto-register), so a stalled categoriser is visible only in logs (medium).
  evidence: Only `txagg.categoriser.categorised` (tag `strategy`) counts successes; `DefaultErrorHandler` logs each retry. Belongs with Epic 7 observability (Story 7.1), tags limited to AD-14's allowed fields.
  resolution: Closed by Story 7.1 (2026-11-27): `txagg.listener.records.retried` and `txagg.listener.records.dead.lettered` (tag `topic`) in categoriser-service and query-api; no alert rule.

## Deferred from: code review of story 6.2 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-6-2-one-sync-at-a-time-with-a-cooldown.md`
  summary: The cooldown compares one instance's `Clock` (the request's `now`) with `completed_at` written from another instance's `Clock`, so clock skew between instances shortens or lengthens the cooldown and can make `Retry-After` exceed `txagg.sync.cooldown` (medium).
  evidence: `RequestSync` passes `now.minus(cooldown)`; `CompleteSyncs` writes `completed_at` from its own clock. One ingestion instance today; fix with the database's `now()` in the admission statement, or cap the wait at the cooldown.
- source_spec: `_bmad-output/implementation-artifacts/spec-6-2-one-sync-at-a-time-with-a-cooldown.md`
  summary: V5 assumes no Story 6.1 instance writes during or after the migration; a still-running 6.1 instance can insert a second in-flight sync (between V5's statements, failing the index build, or later, getting a DuplicateKeyException and a 500) (medium).
  evidence: Single instance and stop-then-start deploys today; a rolling deploy needs a table lock in V5 or a documented "stop old instances first".
- source_spec: `_bmad-output/implementation-artifacts/spec-6-2-one-sync-at-a-time-with-a-cooldown.md`
  summary: The `too-many-requests` (429) problem type is served by ingestion-service but not yet listed in `docs/problem-types.md` (low).
  evidence: query-api's `ProblemTypesDocTest` requires the doc to equal query-api's enum exactly; Story 6.3 makes the doc cover both services and must add the row and relax that test to the union.
  status: closed by Story 6.3 (2026-11-20): the row is listed with a "Served by" column; each service's `ProblemTypesDocTest` checks the rows naming it against its own enum.

## Deferred from: code review of story 3.4 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-3-4-a-customer-sees-categories-on-their-transactions.md`
  summary: A categorised event with a well-formed category code the query-api taxonomy copy lacks (categoriser on a newer taxonomy file) is refused by `read_transaction_category_fk` and retried without limit, holding its partition until query-api is redeployed with the code, with no metric or alert (medium).
  evidence: Intended by the spec's Design Notes (never dead-letter a valid categorisation, never show a nameless category); `CategorisedProjectionIT` proves hold-then-apply. Only `DefaultErrorHandler`'s retry log signals it. Belongs with the Epic 7 metrics item (held partition / retry count), or a deploy rule that query-api ships a taxonomy change first.
- source_spec: `_bmad-output/implementation-artifacts/spec-3-4-a-customer-sees-categories-on-their-transactions.md`
  summary: query-api's dead letters keep their record's partition, so a categorised (or ingested) topic with more partitions than `TXAGG_KAFKA_PARTITIONS` gives the DLT makes the dead-letter send fail and the poison record redeliver forever (medium).
  evidence: `ReadModelConfig.deadLetterPartition` pins `consumed.partition()`; the categorised topic is declared by categoriser-service from its own setting. Same pre-existing pattern in categoriser-service; `.env.example` only documents "keep equal". Fix: a start-up check of source vs DLT partition counts, or an unpinned partition when out of range, in both services.

## Deferred from: code review of story 5.1 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-5-1-a-customer-fetches-one-transaction.md`
  summary: `TransactionByIdApiIT.insert` hand-writes the `read_transaction` column list and values that `TransactionsApiIT.insert`/`insertCategorised` also write, so the two API test fixtures can drift on the next schema change (low).
  evidence: Extracting a shared test fixture means editing `TransactionsApiIT`, which Story 5.2 is changing in parallel; do it once 5.2 has merged (5.4's `overridden_at` is nullable, so it does not break either insert).


## Deferred from: code review of story 4.1 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-4-1-a-customer-retrieves-their-cash-flow.md`
  summary: A rolling upgrade leaves an instance on the pre-V5 code writing `read_transaction` without rollups after V5 commits; those rows have no rollup, and a later loss on them fails with `IllegalStateException` and is retried forever, holding the partition (medium).
  evidence: V5 locks `read_transaction` only during its own copy; single instance and stop-then-start deploys today. Fix with a documented "stop old instances first" or a start-up/scheduled reconciliation using the `RollupReconciliationIT` mismatch query.
- source_spec: `_bmad-output/implementation-artifacts/spec-4-1-a-customer-retrieves-their-cash-flow.md`
  summary: A rollup that disagrees with the read model (drift, a manual edit) makes every later transition of that transaction fail and retry without limit, with no metric or alert (medium).
  evidence: `JdbcDailyRollupStore.lose` throws on a missing row and the check refuses a negative amount; `ListenerFailures` retries any non-poison failure. Belongs with the Epic 7 held-partition metric item.
- source_spec: `_bmad-output/implementation-artifacts/spec-4-1-a-customer-retrieves-their-cash-flow.md`
  summary: `docs/problem-types.md` still lists only `limit` and `cursor` under `invalid-parameter`; it should add a missing, malformed, out-of-years, reversed or longer-than-366-days `from`/`to` and an unknown `granularity` (low).
  evidence: The doc was owned by Story 6.3 during this parallel run; `ProblemTypesDocTest` checks codes only, so nothing fails.
  status: closed by Story 4.4 (2026-11-21): checked; `docs/problem-types.md` `invalid-parameter` already names a missing or malformed `from`/`to`, one outside the years 1 to 9999, `from` after `to`, a range longer than 366 days, and a missing or unknown `granularity` (added with Stories 4.2/4.3).

## Deferred from: code review of story 6.3 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-6-3-sync-is-proven-end-to-end-with-one-token-for-two-services.md`
  summary: Sync log lines are dropped in the ECS console format: `SyncWorkers` puts `syncId` in the MDC and `RunSyncSource` adds `syncId` as a key-value pair again, so Logback's structured encoder throws "Duplicate nested pairs added under 'syncId'" and the line is lost (medium, pre-existing since Story 6.1).
  evidence: Seen in the compose stack (`docker logs <ingestion-service>` shows `ConsoleAppender ... failed to append ... Duplicate nested pairs added under 'syncId'`, 4 times in one e2e run) and in `SyncApiIT` output. Fix: drop one of the two (the MDC entry or the key-value) in `SyncWorkers`/`RunSyncSource`, with a test that logs through the ECS format.
  resolution: Closed by Story 7.1 (2026-11-27): `RunSyncSource` no longer adds `syncId` as a key-value; it comes from the MDC set by `SyncWorkers`.
- source_spec: `_bmad-output/implementation-artifacts/spec-6-3-sync-is-proven-end-to-end-with-one-token-for-two-services.md`
  summary: An expired token is compared across the two services only by each service's own IT (same status and code), not by one e2e request to both (low).
  evidence: Keycloak issues 15-minute tokens and both services allow Spring's default 60 s clock skew, so an expired Keycloak token needs a realm change or a wait of over 16 minutes; `TransactionsApiIT.anExpiredTokenIsUnauthenticated` and `SyncApiIT.anExpiredTokenOrOneForAnotherAudienceOrIssuerIsUnauthenticated` both assert 401 `unauthenticated`, and `SyncE2EIT` shows the 401 bodies are identical.
- source_spec: `_bmad-output/implementation-artifacts/spec-6-3-sync-is-proven-end-to-end-with-one-token-for-two-services.md`
  summary: The e2e sync tests cannot show that the sync, rather than the 5 s scheduled poll of `compose.e2e.yaml`, fetched the emitted records (low).
  evidence: The story's e2e criteria only require the records to be listed after `COMPLETE`/`PARTIAL`; `SyncApiIT` proves ingestion without a scheduled poll (scheduler off). Proving it end to end needs a per-sync fetched count in `SyncView` (an API change) or a stack without the poll scheduler.

## Deferred from: code review of story 5.2 (2026-11-20)

- source_spec: `_bmad-output/implementation-artifacts/spec-5-2-a-customer-filters-their-transactions.md`
  summary: A `nextCursor` written before Story 5.2 (two parts, no filter fingerprint) is refused with `400 cursor` after the deploy, so a client paging across it must restart from the first page (low).
  evidence: `PageCursor.decode` requires three parts. No production clients today; accepting a two-part cursor as "no filters" would fix it if a rolling deploy ever matters.
- source_spec: `_bmad-output/implementation-artifacts/spec-5-2-a-customer-filters-their-transactions.md`
  summary: The filtered list uses catch-all predicates (`cast(:x as T) is null or …`); once pgjdbc server-prepares the statement, PostgreSQL may choose a generic plan that cannot use the V7 business-date or category index (medium, unverified).
  evidence: Results stay correct; only speed is at risk. Settle with `EXPLAIN (ANALYZE)` of a category-filtered page after more than five executions on a large customer; fixes are `plan_cache_mode=force_custom_plan` for the query role or per-shape statements.
- source_spec: `_bmad-output/implementation-artifacts/spec-5-2-a-customer-filters-their-transactions.md`
  summary: V7 is created before V5 and V6 (owned by Stories 4.1 and another in flight); a database that applies V7 first fails Flyway validation when V5/V6 arrive unless they are merged first or `outOfOrder` is enabled (medium).
  evidence: Fresh databases (tests, `down -v`) apply in order and are unaffected; only a persistent dev volume migrated on this branch before V5/V6 merge is hit.
  status: closed by Story 7.3 (2026-11-21): moot; `main` holds `query-api` migrations V5, V7 and V8 (there is no V6), applied in order on every database.

## Story 4.3 (2026-11-21)

- source_spec: `_bmad-output/implementation-artifacts/spec-4-3-a-customer-retrieves-spend-by-period-and-by-source.md`
  summary: The spend rule is written once for 4.3 (`SpendQuery.SPENDING_DEBITS`, `SPEND`, `AWAITING`, `bindRule`); Story 4.2's by-category query, built in parallel, should be refactored to use it so the three spend endpoints cannot drift apart (medium).
  evidence: The two stories ran in parallel worktrees; whichever merges second takes on the other's rule. The cross-endpoint agreement of `totalSpend` and `awaitingCategorisation` is checked by-period against by-source in `SpendApiIT`, but not yet against by-category.
  status: closed by the merge of Story 4.2 onto 4.3 (2026-11-21): `SpendByCategoryQuery` takes the rule from `SpendQuery` (`SPENDING_DEBITS`, `SPEND`, `AWAITING`, `bindRule`), `SpendRollups` is gone, and `SpendApiIT` checks that per currency by-category `totalSpend` and `awaitingCategorisation` equal the sums by period and by source.
- source_spec: `_bmad-output/implementation-artifacts/spec-4-3-a-customer-retrieves-spend-by-period-and-by-source.md`
  summary: A currency with only credits or only transfers in the range has no block on the spend endpoints, while cash flow lists it (low).
  evidence: Chosen to match "each source with spend or pending debits" and 4.2's "groups with spend"; settle alongside 4.2 if the by-category endpoint lists such a currency with zeros.

## Deferred from: code review of story 4.2 (2026-11-21)

- source_spec: `_bmad-output/implementation-artifacts/spec-4-2-a-customer-retrieves-spend-by-category-and-group.md`
  summary: Story 4.3 built its spend queries in parallel; once either PR merges, the other should take the spend rule from `SpendRollups` (`DEBITS`, `SPEND`, `AWAITING`, `bind`) so it is written once (medium).
  evidence: The two stories ran in separate worktrees; `AggregateQueriesTest.spendQueries` is where 4.3's query classes join the check that they use `SpendRollups` and never name `excluded_from_spend` or `'DEBIT'`.
  status: closed by the merge of Story 4.2 onto 4.3 (2026-11-21): `SpendByCategoryQuery` takes the rule from `SpendQuery` (`SPENDING_DEBITS`, `SPEND`, `AWAITING`, `bindRule`), `SpendRollups` is gone, and `SpendApiIT` checks that per currency by-category `totalSpend` and `awaitingCategorisation` equal the sums by period and by source.
- source_spec: `_bmad-output/implementation-artifacts/spec-4-2-a-customer-retrieves-spend-by-category-and-group.md`
  summary: `OVERRIDDEN` debits count toward spend through their rollup category like `CATEGORISED` ones, but no test drives an override, since the override transition is Story 5.4's (low).
  evidence: `RollupKey.of` keys every non-`PENDING` row by its category whatever the status; 5.4 should add an override case to `SpendByCategoryApiIT` beside its reconciliation extension.
  status: closed by Story 5.4 (2026-11-21): `SpendByCategoryApiIT.anOverriddenDebitCountsUnderTheCategoryTheCustomerChoseAndALaterCategorisationDoesNotMoveIt` overrides a debit out of `TRANSFERS`, one into it and a pending one, then sends later categorisations; `RollupReconciliationIT` generates overrides among the events and races them against categorisations.

## Story 4.4 (2026-11-21)

- source_spec: `_bmad-output/implementation-artifacts/spec-4-4-aggregates-match-hand-computed-totals.md`
  summary: The hand-computed data set has no `OVERRIDDEN` transaction; once Story 5.4 adds the override transition, add an overridden row (for example a debit moved into or out of `TRANSFERS`) to `hand-computed/transactions.csv` and rework the expected files by hand (low).
  evidence: The override transition does not exist yet; 4.2's deferred item already asks 5.4 for an override case in `SpendByCategoryApiIT`.
  status: closed by Story 5.4 (2026-11-21): `transactions.csv` gains an `override` column and T13 (UTILITIES overridden to `TRANSFERS`) and T14 (pending, overridden to UTILITIES), each followed by a rule set 2 categorisation that must change nothing; the expected files and `workings.txt` were reworked by hand.
- source_spec: `_bmad-output/implementation-artifacts/spec-4-4-aggregates-match-hand-computed-totals.md`
  summary: `AggregatesMatchTransactionsIT` reconciles range totals per currency, not each period, against the list (low).
  evidence: The story's e2e criterion is per currency over the range; per-period agreement is covered against hand-computed figures by `HandComputedAggregatesApiIT` (day, week and month).

## Story 7.2 (2026-11-21)

- source_spec: `_bmad-output/implementation-artifacts/spec-7-2-the-docs-tell-the-production-story.md`
  summary: The docs mark the category override (Story 5.4) and text search (Story 5.3) as not built; whichever of those stories merges must update `docs/c4/context.md`, `docs/c4/container.md` (query-api row), `docs/production.md` ("Removing an override", "A trigram index for search") and ADR 0017's status line (low).
  evidence: Story 5.4 is being built in parallel and Story 5.3 has not started; on `main` at 360d8a3 `query-api` has no `PUT /transactions/{id}/category` and no `q` parameter, so the docs say so.
  status: partly closed by Story 5.4 (2026-11-21): `docs/c4/context.md`, `docs/c4/container.md` and `docs/production.md` ("Removing an override") now describe the override as built; the search notes (container row, production "A trigram index for search", ADR 0017 status) stay open for Story 5.3.
- source_spec: `_bmad-output/implementation-artifacts/spec-7-2-the-docs-tell-the-production-story.md`
  summary: Nothing checks that `docs/c4` and `docs/adr` still match the code; Story 7.2 corrected drift by reading the code, and the next change can reintroduce it (low).
  evidence: Drift found by hand in Story 7.2: the container diagram had no OTLP backend, short topic names and no dead-letter topics, and described overrides as built; ADR 0005 did not mention outbox row parking (V3). Only `docs/openapi` and `docs/problem-types.md` have tests.

## Story 5.4 (2026-11-21)

- source_spec: `_bmad-output/implementation-artifacts/spec-5-4-a-customer-overrides-a-category-and-it-sticks.md`
  summary: Overrides keep no history and cannot be removed (back to the rule set's category); both are named future work in the README (low).
  evidence: Epic 5 decision: "no override history and no way to remove an override in this build". A removal would be a transition back to `CATEGORISED` with the stored `ruleset_version`, which the row keeps; a history needs its own table.
- source_spec: `_bmad-output/implementation-artifacts/spec-5-4-a-customer-overrides-a-category-and-it-sticks.md`
  summary: `overridden_at` set exactly when the status is `OVERRIDDEN` is checked only in `ReadTransaction`, not by a database constraint, so a row written around the use case (a manual fix, a future migration) could break it and every read of that row would fail with `500` (low).
  evidence: The story's criterion is that V8 adds only the column; `ReadModelMigrationIT.theOverrideTimeComesWithNoConstraintOfItsOwn` pins that. A later migration may add `check ((categorisation_status = 'OVERRIDDEN') = (overridden_at is not null))`.
- source_spec: `_bmad-output/implementation-artifacts/spec-5-4-a-customer-overrides-a-category-and-it-sticks.md`
  summary: A row's `ruleset_version` after an override depends on the order of the race: an override applied before a categorisation keeps the older version, one applied after keeps the newer, though category, status and rollups are the same either way (low).
  evidence: AC "an OVERRIDDEN transaction is unchanged by any TransactionCategorised event"; the version is not shown by the API and only matters to a future "remove the override" (see the first item).
- source_spec: `_bmad-output/implementation-artifacts/spec-5-4-a-customer-overrides-a-category-and-it-sticks.md`
  summary: No end-to-end test overrides a category on the running stack (low).
  evidence: The override is local to query-api (no event, no other service); `CategoryOverrideApiIT` drives it over HTTP with signed tokens against a real database, and `HandComputedAggregatesApiIT` checks the aggregates. An e2e case would add a Keycloak-token write to `e2e-tests`.
  status: closed by Story 7.3 (2026-11-21): `WalkthroughIT` step 5 overrides a categorised debit to `TRANSFERS` with a Keycloak token and checks the day's `totalSpend` drops by exactly its amount.

## Story 7.3 (2026-11-21)

Every item above without a `status: closed` or a `resolution: Closed` is listed under the README's "Known limitations".

- source_spec: `_bmad-output/implementation-artifacts/spec-7-3-a-reviewer-goes-from-clone-to-a-working-system-by-the-readme.md`
  summary: Nothing checks that the README's commands still run as written; Story 7.3 rehearsed them by hand on a fresh clone, and `WalkthroughIT` performs the same steps through Java, not the shell commands (low).
  evidence: A changed response field or parameter would break a README `sed`/`grep` while `WalkthroughIT` stays green. A CI job that extracts the walkthrough's `sh` blocks and runs them against the stack would close it.
- source_spec: `_bmad-output/implementation-artifacts/spec-7-3-a-reviewer-goes-from-clone-to-a-working-system-by-the-readme.md`
  summary: The build and test commands need JDK 25 on the host; there is no Docker-only way to run the tests (low).
  evidence: Testcontainers and the e2e suite's `docker compose stop` need the host's Docker; a Maven container would need the Docker socket, `TESTCONTAINERS_HOST_OVERRIDE` and the Docker CLI. The walkthrough needs no JDK.

## Story 5.3 (2026-11-27)

- source_spec: `_bmad-output/implementation-artifacts/spec-5-3-a-customer-searches-their-transactions.md`
  summary: A search has no statement timeout; a rarely matching `q` reads every one of the customer's rows the other filters leave, holding a pool connection for as long as that takes (medium).
  evidence: The leading-`%` `ILIKE` can use no index and the keyset `limit` cannot stop early when few rows match; no `query-timeout` is set on `JdbcClient`. Accepted at demo volumes by ADR 0017; a timeout mapped to `503`, or the `pg_trgm` index, would bound it.
- source_spec: `_bmad-output/implementation-artifacts/spec-5-3-a-customer-searches-their-transactions.md`
  summary: The `pg_trgm` production path may not serve the catch-all predicate `(cast(:search as text) is null or description ilike …)` under a generic plan, and a GIN on `description` alone has to combine with the `customer_id` keyset scan (medium, unverified).
  evidence: Settle with `EXPLAIN` after more than five executions of the prepared list query with the index in place; if unused, split the predicate or add `btree_gin` on `(customer_id, description)`. Same open question as Story 5.2's V7 indexes (triage row 4).

## Deferred from: Story 7.1 review (2026-11-27)

- No regression test for the `syncId` log-drop fix in `RunSyncSource`: needs a test that captures a sync run's ECS console output and asserts the "Sync source ended" line appears with `syncId` once.
- `TraceE2EIT` checks the source fetch span only for CARD and EFT; POS and cash-voucher use the same wiring but are unchecked end to end.
- Every ingestion unit, including one that fetches nothing, is a root trace: no sampling stance for empty units; state one in `docs/production.md` before production volumes.
- Which `traceparent` a dead-letter record carries (the original copied by `DeadLetterPublishingRecoverer` or the observed template's own) is untested.
- A poison record whose dead-letter publish itself fails is redelivered without counting as retried or dead-lettered.
- The outbox gauges' 2 s query timeout does not cover waiting for a pooled connection (Hikari default 30 s): an exhausted pool can still stall metric export.
- e2e run: ingestion-service restarted once mid-sync (restart count 1, every service near its 384 MiB limit), turning a PARTIAL sync into FAILED. Likely an out-of-memory kill, not proven; check `OOMKilled` and the memory limits before relying on the suite in CI.
