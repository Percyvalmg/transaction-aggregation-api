# Rubric review — ARCHITECTURE-SPINE.md

- Reviewed: 2026-11-16
- Inputs: `ARCHITECTURE-SPINE.md`, `SPIKE-01-stack-validation.md`, `SPEC.md`, `stack.md`, `category-taxonomy.md`, `architecture-diagrams.md`
- Method: read against the seven-point good-spine checklist. Mermaid checked by hand (no `mmdc` available). Pinned versions checked for existence on Docker Hub, Quay and `repo1.maven.org`: all exist.

## Verdict

Sound on the pipeline invariants (outbox, idempotency, ownership, tenancy), but not yet safe to hand to independent builders: the dependency diagram cannot be enforced as written, one DLT name collides, and several shared bootstrap items (topics, database roles, demo customers, cross-service tests) have no owner.

## Findings

Severity: critical / high / medium / low. No critical findings.

### High

**H1 — Dependency diagram contradicts AD-13 and is unbuildable as an ArchUnit rule** (Design Paradigm, AD-13)
The diagram says "Anything not drawn is forbidden". Not drawn: `adapter.in -> adapter.out`, `adapter.* -> domain`, `config -> domain`, `config -> contracts`.
- AD-13 allows query-api read endpoints to call a query class in `adapter.out.persistence` directly. That is `adapter.in -> adapter.out`, which the diagram forbids.
- A persistence or source adapter that implements a port whose signature uses a domain type must import `domain`. The diagram forbids it.
- AD-13's ArchUnit test "fails the build on a violation of the dependency diagram", so each service's first adapter fails the build, or each agent relaxes the test differently.
Fix: add `AIN --> DOM`, `AOUT --> DOM`, `CFG --> DOM`, `CFG --> CON` to the diagram, and state the query-api read exception as a named edge (`adapter.in.rest -> adapter.out.persistence` query classes, query-api only).

**H2 — DLT name collides for the topic with two consumers** (AD-6, AD-5)
AD-6 sends failures to `<topic>.dlt`. `txagg.transaction.ingested.v1` is consumed by both categoriser-service and query-api, so both write to `txagg.transaction.ingested.v1.dlt`. The topic then has two producers, no entry in the AD-5 table, and no way to tell which consumer failed. Consumer group ids are also not fixed anywhere.
Fix: fix group ids as `txagg.<service>` and name the DLT `<topic>.<group>.dlt`; add the DLTs to the AD-5 table with their sole producer.

**H3 — Shared bootstrap has no owner: topics, database roles and schemas, demo customers** (AD-2, AD-5, AD-10, AD-12, Deferred)
Three things every unit needs and none is told to create:
- Topics. Partition counts are deferred as "deployment tuning", but nothing says who creates topics in compose and tests (broker auto-create, producer `NewTopic`, consumer `NewTopic`, init container). A producer and a consumer can each declare the topic differently.
- Database roles and schemas. AD-2 requires a role per service with privileges on its own schema only. A service's Flyway run cannot create its own restricted role. Compose needs an init script, and every service's Testcontainers IT needs the same one. The database name is also unstated.
- Demo customers. The same `customer_id` values must exist in the Keycloak realm, the ingestion customer registry and mock-sources data. AD-10 says the registry "uses the same values" but names no source of truth and no owner. How the registry is populated is not stated.
Fix: add one AD ("Shared bootstrap") that names a single owner and file for each: the sole producer declares its topics, one `db/init` script shared by compose and all ITs creates roles and schemas, and one demo-customer fixture file feeds the realm import, the registry seed migration and the mock data.

### Medium

**M1 — Contract tests against "mock-sources itself" conflict with AD-1 and with the CI order** (AD-12, AD-1, Environments)
"Each adapter's contract test runs against `mock-sources` itself" has two readings. A test-scoped Maven dependency on `mock-sources` breaks AD-1 ("depends on no other service module"). A Testcontainers image needs the image built before tests, but CI runs tests "then image build". The four payload shapes also have no stated owner (mock defines and adapter conforms, or the reverse).
Fix: state that mock-sources owns the payload contract (its OpenAPI), that ingestion ITs start it as a container, and that the image is built before the integration-test phase.

**M2 — No home for cross-service tests** (Tests convention, AD-1, Capability map)
CAP-2, CAP-5, CAP-11 and CAP-12 success criteria need the whole pipeline running (stop one mock and the rest flow; one trace end to end; README call returns categorised data). AD-1 forbids a service module from depending on another. No module, convention or CI step owns an end-to-end or compose smoke test. The spec's "API tests" are also unplaced.
Fix: add a Tests rule: API tests live in the owning public service as ITs; one end-to-end suite lives in a named module or script that runs against `docker compose` and is a CI step.

**M3 — Override versus categorised-event race is not fixed** (AD-7, AD-6, AD-9)
"No event ever changes an `OVERRIDDEN` transaction's category" is an outcome, not a mechanism. The override arrives by REST and the categorised event by Kafka, so they are concurrent. A read-then-write handler can read `PENDING`, lose the race to the override, and write `CATEGORISED`. The rollup delta then also goes wrong. AD-11 shows the expected style ("enforced by a unique partial index, not by application locking"); AD-6, AD-7 and AD-9 do not have an equivalent.
Fix: require every read-model transition and its rollup delta to be a conditional update on the row (`WHERE status <> 'OVERRIDDEN' AND ruleset_version <= :v`) or to take a row lock first, with the rollup delta computed from the row's before and after state.

**M4 — Scheduled poll and on-demand sync can run the same `(source, customer)` unit at once** (AD-3, AD-11)
Both invoke the AD-3 use case from the same cursor. `ON CONFLICT DO NOTHING` protects the rows, but nothing protects the cursor: the slower run can commit an older cursor over a newer one. The scheduler and sync epics are separate units.
Fix: add to AD-3: the unit locks the cursor row (`SELECT ... FOR UPDATE`, or skip if locked) for the whole unit, and the cursor only moves forward.

**M5 — Time limiter does not fit a synchronous port and was not spiked** (AD-12, SPIKE-01)
Resilience4j's `@TimeLimiter` works only on `CompletionStage` or reactive return types. The `TransactionSource` port is described as a synchronous "fetch a page, return candidates and next cursor". SPIKE-01 validated client timeouts, circuit breaker and bulkhead, not the time limiter. "Polled on independent executions" is also too vague to enforce, and the Rule never states the per-source thread isolation that "Prevents" claims.
Fix: either drop the time limiter and rely on per-client connect and read timeouts (spiked), or fix the port's return type as `CompletableFuture` with a thread-pool bulkhead per source; replace "independent executions" with the concrete mechanism.

**M6 — Capability map and AD "Binds" disagree** (Capability → Architecture Map)
An agent that builds from a map row misses binding rules:
- AD-2 binds CAP-3, 5, 6, 7, 9 and appears in no map row.
- CAP-9 row omits AD-10 (tenancy) and AD-7 (pending is not Uncategorised), both of which bind CAP-9.
- CAP-8 row omits AD-7. CAP-7 row omits AD-8.
- CAP-11 row omits AD-5 and AD-12, which bind CAP-11.
- AD-1 and AD-13 bind "all" but appear only under CAP-1 and CAP-8.
Fix: regenerate the map's "Governed by" column from the ADs' Binds lines, and add a line that AD-1, AD-2, AD-13 and the conventions apply to every row.

**M7 — Stack pins differ from what SPIKE-01 ran** (Stack, Deferred)
The spike ran `postgres:17-alpine` and `apache/kafka:4.1.0`. The stack pins PostgreSQL 18.7 and Kafka 4.2.2. The tags exist, but the combination is untested, and the Deferred table cites the spike as proof that Avro with the registry works. PostgreSQL 18 images also moved the data directory, which affects the compose volume path. Three more mandated behaviours were explicitly not spiked: trace propagation through the outbox (AD-14), `BACKWARD` compatibility rules (AD-5), and the time limiter (M5).
Fix: either pin the images the spike ran, or mark the newer pins and the three unspiked behaviours as open questions to prove in the first epic.

### Low

**L1 — AD-11 claims to prevent a cooldown race but gives no mechanism.** Only the in-flight limit is index-enforced. Also unstated: whether a `FAILED` sync starts the cooldown, and the status code when the in-flight sync is returned. Fix: state the cooldown check and the sync insert happen in one transaction under a per-customer lock; name the status code.

**L2 — AD-9 "distinct pending marker" is vague.** The rollup key includes `category_code`, and the pending marker is "not a category". Fix: name it (for example a `categorised boolean` key column with `category_code` null when false).

**L3 — AD-5 names every field except the card reference.** "Masked card reference" has no field name or format. Nullability of `mcc` and the card reference for non-card sources is unstated. Fix: name the field and format (for example `cardRef`, last four digits only) and mark both nullable.

**L4 — "No full card numbers anywhere" is bound only on events.** The spec constraint covers the whole system. AD-12 does not stop mock-sources from emitting a full number or ingestion from storing one. Fix: add to AD-12 that mocks emit only masked references.

**L5 — Re-categorisation trigger is not purely internal to the categoriser.** The categoriser stores no per-transaction state (AD-4), so re-categorising means replaying the ingested topic, which depends on retention, itself deferred as "deployment tuning". Fix: note the dependency in the Deferred row, or state that ingested-topic retention is unlimited in this build.

**L6 — AD-10 "same configuration keys" and "audience" are unnamed.** Two resource servers can pick different property names or audiences. Fix: name the keys (`txagg.security.issuer-uri`, `txagg.security.audience`) and the audience value.

**L7 — Security envelope is partly silent.** Not decided or deferred: authentication on the mock-sources admin endpoint, Actuator exposure, and whether the categoriser exposes any HTTP beyond Actuator. Fix: one line under Conventions or Deferred.

**L8 — AD-8 "seeded by migration from that file" has no mechanism.** A SQL migration cannot read a file in the `contracts` jar, and a versioned migration does not rerun when the file changes. The file format is also unstated. Fix: state the format and "repeatable Java migration reading the classpath resource".

**L9 — AD-3 does not say an outbox row is written only when the insert took effect.** "Their outbox rows" is ambiguous on a conflict. SPIKE-01 has the rule; the spine dropped it. Fix: add "no outbox row when the insert conflicts".

**L10 — AD-4 specifies `SKIP LOCKED` and also "one relay instance".** The lock clause serves only the deferred multi-relay case, and the single-instance rule has no enforcement. Fix: keep one; say how single-instance is guaranteed (compose runs one replica).

**L11 — Log format is "structured JSON" with no named format.** Three services can emit three shapes. Fix: name the Boot structured-logging format (for example `ecs`).

**L12 — Diagram and table gaps.** Mermaid syntax is valid in all four diagrams. The container diagram omits the OTLP backend that Environments lists, and the Keycloak key-fetch edges from ingestion and query-api. `SYNC_SOURCE_STATUS` is in the entity diagram but not in the AD-2 ownership table; "ruleset version" and "override state" are in AD-2 but not in the diagram. Fix: align the three.

**L13 — Frontmatter `altitude: feature` with `scope: whole system`.** The level below is epics, so the altitude label looks wrong. Fix: set the altitude to the system level.

**L14 — Mock-sources layering is undefined.** AD-13 binds "all services" and then names three. Fix: state that mock-sources is exempt from the paradigm table.

**L15 — Spike used `decimal(18,2)`; the spine fixes `decimal(19,4)`.** Not a conflict, but the money round trip was proven at a different precision. Fix: cover in the first contracts test.

**L16 — Terseness.** Rationale clauses inside Rules: "so it uses no outbox" (AD-4), "so the categoriser never emits a null category" (AD-7), "so a hung source cannot delay another" (AD-12). Vague terms: "bounded retries" (AD-6), "independent executions" (AD-12). Fix: cut the clauses; give the retry count and backoff as `txagg.*` properties.

## Checklist summary

| # | Check | Result |
|---|---|---|
| 1 | Fixes the real divergence points | Gaps: H3, M1, M2, M3, M4 |
| 2 | Each Rule enforceable and prevents its "Prevents" | Fails: H1 (AD-13), M3 (AD-7), M5 (AD-12), L1 (AD-11) |
| 3 | Deferred items cannot cause divergence | Two leak: topic creation (H3), re-categorisation trigger (L5) |
| 4 | Covers CAP-1..CAP-12 | All twelve covered; map inconsistent with Binds (M6) |
| 5 | Every dimension decided, deferred or open | Silent: bootstrap ownership (H3), cross-service tests (M2), parts of security (L7) |
| 6 | Internal consistency and diagrams | H1, H2, M1, L12; Mermaid syntax valid |
| 7 | Terseness | Minor (L16) |
