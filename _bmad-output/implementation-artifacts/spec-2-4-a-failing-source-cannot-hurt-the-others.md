---
title: 'Story 2.4: A failing source cannot hurt the others'
type: 'feature'
created: '2026-11-18'
status: 'done'
baseline_commit: '4c78d6fd1e2d664441153ed8d88953cb97db81c9'
route: 'dispatch'
review_loop_iteration: 1
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-2-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
  - '{project-root}/docs/adr/0007-resilience4j-for-source-adapter-resilience.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** All four sources flow, but one poll round walks every source in turn on one thread with no breaker or bulkhead, so a hung or failing source delays or starves the others, and the mock cannot simulate a bad source.

**Approach:** Give `mock-sources` a per-source fault admin endpoint (latency, hang, error rate, fail-next count; read; reset), wrap each adapter's `fetchPage` in its own Resilience4j retry, circuit breaker and bulkhead, and poll each source on its own scheduled execution. Prove it with mock tests, an ArchUnit rule and ingestion ITs against the packaged image.

## Boundaries & Constraints

**Always:**
- Story 2.4 of `epics.md` (lines 968-1015) is the acceptance source; every criterion applies.
- Mock admin, package `mocks.admin`: `GET|PUT|DELETE /admin/sources/{source}/faults`, `{source}` one of `CARD`, `EFT`, `CASH_VOUCHER`, `POS`. Body/response `{latencyMs, hang, errorRate, failNext}` (0-60000 int; boolean; decimal 0-1; 0-1000 int). PUT replaces that source's settings, DELETE resets to normal (and releases hung requests), GET reads. Bad source/body/values → `400 {reason}` like emit, never echoing values. In-memory, no token.
- A servlet filter applies a source's faults only to its own data path (`/card/`, `/eft/`, `/cash-vouchers/`, `/pos/`): add latency; then if hung, block until reset or hang cleared (cap 5 min); then if `failNext > 0` decrement and fail; else fail with probability `errorRate`. Failure = `503 {"error":"injected_failure"}`. Admin, actuator and other sources untouched.
- Ingestion: `resilience4j-spring-boot4` 2.4.0 (version property in root pom) and `spring-boot-starter-aspectj`. Each adapter's `fetchPage` carries `@Retry`, `@CircuitBreaker`, `@Bulkhead` named `card`, `eft`, `cash-voucher`, `pos`; instances configured in `application.yaml` from a shared default: breaker count window 10, min calls 5, failure rate 50%, open wait 30s, automatic open→half-open, 2 half-open calls; semaphore bulkhead 2 concurrent, no wait; retry 3 attempts, 500ms, ignoring `CallNotPermittedException` and `BulkheadFullException`. No fallbacks: a failed or rejected fetch throws and the unit ends `FAILED` with the cursor unchanged.
- Decision (review loop 1, human): only transient failures are retried and counted by a breaker — I/O errors, timeouts and 5xx. A non-transient failure (4xx, unreadable or wrongly shaped body, missing id/cursor field, bad stored cursor) fails that customer's unit with the cursor unchanged, is not retried, and is ignored by the breaker. Adapters throw `NonTransientSourceException extends IllegalStateException` (package `adapter.out.source`) for these; retry and breaker `ignore-exceptions` list it. The breaker also ignores `BulkheadFullException`.
- Independent executions: `PollScheduler` owns a private task scheduler (one thread per wired source, not a context bean) and runs `PollRegisteredCustomers.poll(Source)` per source at `poll-interval` fixed delay; `poll()` stays. Relay keeps Boot's scheduler (pool 1).
- ArchUnit: new rule — Resilience4j annotations only on classes under `adapter.out`, with violating fixtures in `adapter.in` and `config`.
- README: fault endpoint section, labelled a test and demo control over synthetic data, commands that work as written.

**Never:**
- No metrics, outcome tags or e2e isolation test (Story 2.5); no `TransactionSource`/`FetchSourceForCustomer`/`IngestionStore` change; no time limiter; no migration.
- No Resilience4j import in `domain`/`application`; no shared breaker/bulkhead instance.
- No stub or WireMock in ITs; the packaged mock image only.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Fault isolated | POS `errorRate=1` | POS 503; CARD/EFT/CASH_VOUCHER 200 | N/A |
| Breaker opens | POS `failNext=1000`, units run | `pos` OPEN, others CLOSED; `failNext` stops decreasing (calls don't reach mock); other sources stored | unit FAILED, cursor unchanged, 0 rows |
| Recovery | reset, emit 3 POS, wait > open wait | half-open → closed by itself; next unit stores the 3 once | N/A |
| Bulkhead | POS hung, 2 fetches in flight, 3rd | 3rd `BulkheadFullException`; EFT fetch served | N/A |
| Transient | POS `failNext=1` | fetch succeeds on retry; no duplicate rows | N/A |
| Non-transient | one customer's fetch answers 4xx (e.g. stale POS `startingAfter`) | that unit FAILED, cursor unchanged, one call (no retry); `pos` breaker stays CLOSED; other customers of POS ingested | `NonTransientSourceException` |
| Hung poll | scheduler on, POS hung | CARD records emitted meanwhile are stored within a few intervals | N/A |
| Bad admin | `source=FOO`, `errorRate=2`, `latencyMs=-1`, bad JSON | 400 `{reason}` | no value echoed |

</frozen-after-approval>

## Code Map

- `mock-sources/.../mocks/admin/{EmitController,EmitErrorHandler,Source}.java` -- refusal pattern to mirror; add `FaultController`, `SourceFaults` (thread-safe per-source state), `FaultInjectionFilter`.
- `mock-sources/.../mocks/config/ActuatorExposureFilter.java` -- filter pattern (path from `RequestPath`); fault filter runs after it.
- `mock-sources/src/test/.../{TestHttp,RunningMock}.java`, `admin/AdminEmitTest.java` -- test patterns.
- `ingestion-service/.../adapter/out/source/*/*TransactionSource.java` -- annotate `fetchPage`; classes stay non-final, beans in `IngestionConfig` (called from `FetchSourceForCustomer`, another bean → proxied).
- `ingestion-service/.../application/PollRegisteredCustomers.java` -- add `poll(Source)`, `sources()`.
- `ingestion-service/.../adapter/in/scheduler/PollScheduler.java` -- replace `@Scheduled` with `SmartLifecycle` + private `ThreadPoolTaskScheduler`.
- `ingestion-service/src/main/resources/application.yaml` -- `resilience4j.*` block; `spring.task.scheduling.pool.size: 1`.
- `ingestion-service/src/test/.../{ArchitectureRules,ArchitectureTest}.java`, `archfixture/{adapter/in,config,adapter/out}` -- new rule + fixtures.
- `ingestion-service/src/test/.../{MockSources,ScheduledIngestionIT,SharedDatabaseContext}.java` -- add fault helpers; IT patterns.
- `ingestion-service/src/test/.../application/PollRegisteredCustomersTest.java` -- extend.

## Tasks & Acceptance

**Execution:**
- [x] `mock-sources/.../admin/{SourceFaults,FaultController,FaultInjectionFilter}.java` -- admin + filter per Always.
- [x] `mock-sources/src/test/.../admin/{FaultControllerTest,FaultInjectionTest}.java` -- set/read/reset, validation, isolation per source, latency, hang released by reset, failNext count, errorRate 1/0, admin/actuator unaffected.
- [x] `pom.xml`, `ingestion-service/pom.xml` -- deps.
- [x] four adapters + `application.yaml` -- annotations and instances.
- [x] `PollRegisteredCustomers.java`, `PollScheduler.java`, `PollRegisteredCustomersTest.java`, new `PollSchedulerTest.java` -- per-source executions; a blocked fake source does not delay another's polls.
- [x] `ArchitectureRules.java`, `ArchitectureTest.java`, fixtures -- annotation rule.
- [x] `MockSources.java`, new `SourceIsolationIT.java` -- matrix rows Breaker/Recovery/Bulkhead/Transient/Hung poll against the image (short open wait via properties); adapters are AOP proxies with own named instances.
- [x] `adapter/out/source/NonTransientSourceException.java` + four adapters (and their unit tests) -- 4xx/bad body/missing id/bad cursor throw it; I/O, timeout, 5xx stay transient; matrix row Non-transient in `SourceIsolationIT`.
- [x] Review fixes to carry: `SourceIsolationIT` pins retry `ignore-exceptions`, retry wait and breaker `ignore-exceptions` (predicate tests); a `SourceFaults` unit test of a fractional `errorRate` through the `RandomGenerator` seam; `PollScheduler.stop()` awaits interrupted rounds (short bound); each poll observation carries a low-cardinality `source` key-value; README says the bulkhead guards concurrent callers (Epic 6 sync), not the single poll thread, and that reset releases hung requests (latency-delayed ones finish their delay).
- [x] `README.md` -- fault controls section; transient vs non-transient failures.

**Acceptance Criteria:**
- Given the four adapters, when the context starts, then each is proxied with its own breaker, bulkhead and retry named after its source, configured in `application.yaml`.
- Given `spring-boot-starter-aspectj`, then ArchUnit passes and fails on its fixtures.
- Given `./mvnw verify`, then all existing tests stay green.

## Implementation Notes

- Beyond spec: `PollScheduler` wraps each round in Spring's `tasks.scheduled.execution` observation; without it the outbox `traceparent` was null (`@Scheduled` supplied that span before). `IngestionConfig` passes the `ObservationRegistry`.
- `errorRate` held as `BigDecimal`; PUT with a field omitted = normal; unknown fields refused.
- Verify needs `JAVA_HOME` = JDK 25 (`/usr/libexec/java_home -v 25`). Module verify green; `SourceIsolationIT` 5/5, `FaultControllerTest` 27/27, `FaultInjectionTest` 7/7, `PollSchedulerTest` 3/3.

## Spec Change Log

- Loop 1 (triage #1-#2, intent_gap): every adapter failure was retried 3× and recorded by the source-wide breaker, so one customer's stale-cursor 400 after a mock restart could open the breaker and stall the source's other customers. Amended: frozen Always gains the transient-only decision; matrix gains a Non-transient row; tasks gain the exception type and the carried review fixes (triage #3-#9). Known-bad state avoided: per-customer data errors tripping a source-wide breaker; bulkhead rejections counting as breaker failures. KEEP: mock `SourceFaults`/`FaultController`/`FaultErrorHandler`/`FaultInjectionFilter` design and their tests (27+7 cases, `BigDecimal` errorRate, unknown fields refused, PUT replaces, omitted = normal); `PollScheduler` as `SmartLifecycle` with a private one-thread-per-source `ThreadPoolTaskScheduler` wrapped in the `tasks.scheduled.execution` observation (needed for outbox `traceparent`); `PollRegisteredCustomers.poll(Source)`/`sources()`; `RESILIENCE_INSTANCE` constants; yaml default-config + four instances; ArchUnit rule checking class/method/field annotations with fixtures `adapter.in.InboundRetries`, `config.ConfigGuardedByCircuitBreaker`, `adapter.out.OutboundGuardedByResilience4j`; `SourceIsolationIT` structure (shared mock, 2s open wait, POS response timeout 60s, `failNext` proves calls stop reaching the mock); `MockSources` fault helpers; `TestHttp.putJson/delete/getAsync`; README fault-controls section with curl examples. Retry staying outside the breaker (each transient attempt counts) is accepted.

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | blind+edge | Non-transient failures (4xx such as a stale-cursor 400, bad body, missing saleId) are retried and recorded by the breaker, so one customer's bad cursor can open the whole source's breaker | medium | Adapters throw `IllegalStateException` for every failure (e.g. `PosTransactionSource` onStatus); no retry/record filter in yaml. 3 demo customers, one with a stale POS cursor after a mock restart = 3 failures + ~2 successes per round in a window of 10, so the breaker opens and the other two customers stall. Intent does not say whether a per-customer error may trip a source-wide breaker | intent_gap |
| 2 | blind | Retry outside the breaker means one failing unit records 3 breaker failures | medium | Default aspect order Retry(CircuitBreaker(Bulkhead)); same harm as #1 (amplifies per-customer failures); answer depends on #1's decision | intent_gap (with #1) |
| 3 | blind+vgap | `BulkheadFullException` is recorded as a breaker failure | low | Breaker wraps bulkhead; breaker config has no `ignore-exceptions` | patch |
| 4 | vgap+blind | Retry `ignore-exceptions` not pinned by any test | low | IT checks only `maxAttempts`; deleting the block fails no test | patch |
| 5 | vgap | Fractional `errorRate` draw untested | low | Only 0 and 1 exercised; `RandomGenerator` seam unused | patch |
| 6 | blind | Bulkhead never fills in production (one thread per source) | low | True; the bulkhead is for concurrent callers (Epic 6 sync); README should say so | patch |
| 7 | blind+edge | `PollScheduler.stop()` doesn't await interrupted rounds | low | `shutdown()` without await; round may touch store while context closes | patch |
| 8 | blind | Poll observation has no `source` tag | low | All four rounds observed with identical tags | patch |
| 9 | blind+edge | Reset doesn't release latency-delayed requests; README says held requests are released | low | `delay` uses `sleep`; fix README wording to hung requests | patch |
| 10 | blind | Open breaker logs a FAILED line per customer per round at INFO | low | 3 lines/round in demo; fix adds branching; 2.5 owns outcome reporting | reject |
| 11 | blind | Hang cap expiry serves normally | low | As spec'd ("cap 5 min") and README says "at most 5 minutes" | reject |
| 12 | blind | PollSchedulerTest non-overlap assertion trivial | false | It shows the hung source's round isn't re-entered while the other source keeps polling | reject |
| 13 | blind | Arch rule `hasSize(3)` brittle; programmatic R4j use not caught | low | Spec scoped the rule to annotations; size pin is intentional | reject |
| 14 | blind | `poll()` unused in production | low | Used by tests; harmless | reject |
| 15 | blind | IT hard-codes instance names instead of constants | low | Constants are asserted equal to the list in the same test | reject |
| 16 | edge | `errorRate` below 1e-6 truncates to 0 | low | Unlikely input; fix adds a branch | reject |
| 17 | vgap | Card timeout/refused-connection tests don't assert the message omits URL/customer id (other three adapters do) | low | Confirmed `CardTransactionSourceTest:368-391` only checks type | patch |
| 18 | blind+edge | Interrupted round on stop keeps looping customers; each fetch fails as transient, is retried, recorded and logged FAILED | low | `poll(Source)` loop has no interrupt check; `stop()` interrupts; happens on every shutdown mid-round; one-line break | patch |
| 19 | blind | README says breaker opens once "5 of its last 10 calls have failed" | low | Config is min 5 calls at >=50% failure, so 3 of the first 5 opens it; README wrong | patch |
| 20 | blind+edge | PUT without `application/json` gets Spring 415 without `{reason}`, contrary to README/controller promise | low | `FaultErrorHandler` maps only `HttpMessageNotReadableException` | patch |
| 21 | edge | 408/429 classed non-transient | low | Follows the human decision (4xx non-transient); mock never sends them | reject |
| 22 | edge | Source-wide 401/403 never opens the breaker | low | Same decision; no credentials in this system | reject |
| 23 | edge | Card whitespace body → null root → NPE (transient) | maybe-false | Jackson 3 `readTree` of empty content returns a missing node, and `path("content")` then fails as non-transient; would need a test to settle; only low if true | reject |
| 24 | edge | Stop timeout passing leaves round running; restart could overlap | low | Requires a fetch outliving 5s after interrupt and a restart; not in lifecycle | reject |
| 25 | edge | `poll(Source)` with an unwired source fails per customer, not once | low | Only called with `poll.sources()`; unreachable | reject |
| 26 | edge | Mock hung threads accumulate / delay shutdown | low | Demo control, 5 min cap documented | reject |
| 27 | edge | `errorRate` < 1e-6 truncates | low | Carried #16 | reject |
| 28 | blind | Transient decided by exclusion (bugs retried) | low | Decision as recorded; bugs fail loudly anyway | reject |
| 29 | blind | Aspect order relies on Resilience4j defaults | low | yaml comment documents it; defaults are stable | reject |
| 30 | blind | Recovery IT closes half-open via two fetches implicitly | low | Unit always fetches data page then empty page; test-only | reject |
| 31 | blind | No breaker state logs/health; open breaker logs per customer | low | Story 2.5 owns per-source outcomes; carried #10 | reject |
| 32 | blind | Instance names not enforced distinct | low | IT asserts four distinct instances | reject |
| 33 | blind | `poll()` unused, logs "ALL" string | low | Carried #14 | reject |
| 34 | blind | `forStatus` edges untested; 5xx test style; no scheduler ErrorHandler test | low | 4xx/5xx covered per adapter; default task error handler logs and keeps schedule | reject |

## Design Notes

`failNext` is added beside latency/hang/error rate so retry and "calls no longer reach the mock" are tested deterministically: GET shows the remaining count, which stops falling once the breaker rejects. A dedicated poll scheduler (not a bean) keeps Boot's scheduler for the relay and needs no pool-size arithmetic when sources change.

## Verification

**Commands:**
- `docker compose build mock-sources && ./mvnw -q -pl mock-sources,ingestion-service -am verify` -- expected: green.
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up --detach --build --wait && ./mvnw -q -pl e2e-tests -Pe2e verify` -- expected: green.
- `scripts/sonar-check.sh` -- expected: no new issues before push.
