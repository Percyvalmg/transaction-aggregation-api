---
title: 'Story 2.2: Cash-voucher transactions flow'
type: 'feature'
created: '2026-11-17'
status: 'done'
route: 'dispatch'
baseline_commit: 'e6c8f82e516c159fd258201ca82c960d72f5b980'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-2-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `CARD` and `EFT` flow end to end, but `mock-sources` serves no `CASH_VOUCHER` endpoint and `ingestion-service` has no cash-voucher adapter, so a customer's voucher purchases and redemptions never reach `GET /transactions`.

**Approach:** Serve `CASH_VOUCHER` from `mock-sources` exactly as `contracts/.../sources/cash-voucher.openapi.yaml` fixes it (source-wide `seq` cursor, epoch milliseconds, `ISSUED`/`REDEEMED`, numeric `value`), add a `CashVoucherTransactionSource` adapter mirroring the EFT one, wire it into the existing poll round, and prove it with mock contract tests, an adapter contract IT against the packaged image, the scheduled IT and the e2e walkthrough.

## Boundaries & Constraints

**Always:**
- Story 2.2 of `epics.md` (lines 874-919) is the acceptance source; every criterion applies.
- `TransactionSource`, `SourcePage`, `FetchSourceForCustomer`, `PollRegisteredCustomers`, `IngestionStore`, `CanonicalCandidate`, the card and EFT adapters and their settings stay unchanged. No migration.
- Mock: package `com.percyvalmasuku.txagg.mocks.cashvoucher`; in-memory, append-only; one source-wide `seq` (starting at 1) numbers every event of every customer; ids `CV-%08d` of that `seq`; seeded at start-up for every demo customer from `txagg.mock.seed` (25 each, interleaved like EFT); implements `SourceEmitter` so `/admin/emit` and the background generator cover it.
- Mock endpoint `GET /cash-vouchers/events?accountRef&sinceSeq&max`: returns the account's events with `seq > sinceSeq`, at most `max`, in `seq` order; `lastSeq` = highest returned `seq`, or `sinceSeq` when none. `sinceSeq` beyond the current end is not an error (empty, echoed). `accountRef` required lower-case UUID; `sinceSeq` required integer 0..`Long.MAX_VALUE`; `max` 1-500, default 100. Any refusal is `400` `{status:400, detail}` whose detail never echoes the value.
- Mock data: `value` a JSON number, positive, exactly two decimals (`BigDecimal` scale 2, never `double`), `currencyCode` `ZAR`; `occurredAtEpochMs` = record instant in ms; `eventType` and `outlet` walked by sequence from a catalogue so any run covers every entry, including both `ISSUED` (voucher purchase) and `REDEEMED` (voucher redemption), outlet names synthetic (e.g. `Demo Cash Outlet 12`, retail and spaza-style outlets).
- Adapter: package `adapter.out.source.cashvoucher`, own `HttpClient`/`RestClient` with own connect and response timeouts (`CashVoucherSourceSettings`, same validation as EFT). Cursor = `lastSeq` as decimal text; absent cursor → `sinceSeq=0`; a cursor that is not a non-negative long fails the fetch. Requests `max=500`. Empty `events` → `SourcePage.empty()`. Mapping: `voucherEventId`→id; `value` read exactly (JSON number parsed as `BigDecimal`, `toPlainString`), non-number → null; `currencyCode` as given; `ISSUED`→`DEBIT`, `REDEEMED`→`CREDIT`, else null; `occurredAtEpochMs` integral number → decimal text, else null; `localZone` null; description = `Cash voucher purchase | <outlet>` / `Cash voucher redemption | <outlet>` (blank outlet → label alone; unknown type → outlet alone, rejected anyway for direction); `mcc` and `maskedCardRef` null. Bad fields reject the candidate, never the page. Non-2xx, unreadable body, missing `events` array, or events with a missing/non-integral `lastSeq` (or one not above the cursor) fail the fetch; error messages never include URL or body.
- Config `txagg.ingestion.cash-voucher.{base-url,connect-timeout,response-timeout}` (defaults `http://mock-sources:8080`, `2s`, `5s`), required like `eft`; env vars in `compose.yaml` and `.env.example`.

**Never:**
- No Resilience4j, failure-injection controls or metrics (Stories 2.4/2.5); no POS work.
- No shared settings/HTTP helper refactor across adapters; no stub or WireMock in contract ITs.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| First page | `sinceSeq=0`, 25 seeded | 25 events in `seq` order, `lastSeq` = 25th `seq` | N/A |
| Caught up | `sinceSeq` = last `seq` | `events: []`, `lastSeq` = `sinceSeq` | N/A |
| Resume | 3 emitted after reading to end | exactly the 3, in order | N/A |
| Unknown account | well-formed UUID not in fixture | `events: []`, `lastSeq` = `sinceSeq` | N/A |
| Bad params | missing/negative/`x` `sinceSeq`, `max` 0/501/`x`, upper-case or missing `accountRef` | 400 | detail omits value |
| Adapter, bad record | `eventType: "VOID"`, `value: "12.00"` (string) | candidate rejected, page ok | N/A |
| Adapter, exact money | `value: 1234567.89` | amount `1234567.89`, no float drift | N/A |
| Adapter, 500 / timeout | server error or slow | fetch throws; unit FAILED, cursor unchanged | IllegalStateException, no URL/body |

</frozen-after-approval>

## Code Map

- `contracts/src/main/resources/sources/cash-voucher.openapi.yaml` -- the description; read only.
- `mock-sources/.../mocks/eft/{EftController,EftMock,EftPayment,EftPaymentStore,EftRecordFactory}.java` -- pattern to mirror; store keeps per-customer list plus global sequence (here the `seq` is stored on the event; `after` = first index with `seq > sinceSeq`, binary search).
- `mock-sources/.../mocks/admin/{Source,SourceEmitter,EmitController}.java` -- `Source.CASH_VOUCHER` exists; emit picks up any `SourceEmitter` bean; no change.
- `mock-sources/src/test/.../eft/{EftContractTest,EftMockTest,EftPaymentStoreTest}.java`, `TestHttp` (`allEftRecords`, `eftTotal`) -- test patterns; add cash-voucher helpers to `TestHttp`.
- `mock-sources/src/test/.../admin/AdminEmitTest.java:110` -- `CASH_VOUCHER` listed as refused; move to accepted (POS stays refused). `generator/GeneratorTest.java:119,149-152` -- add voucher totals.
- `ingestion-service/.../adapter/out/source/eft/{EftTransactionSource,EftSourceSettings}.java` -- adapter pattern; unchanged.
- `ingestion-service/src/test/.../application/fakes/SequenceCashVoucherSource.java` -- confirms the port fits this cursor; unchanged.
- `ingestion-service/.../config/{IngestionConfig,IngestionProperties}.java`, `src/main/resources/application.yaml` -- add `CashVoucher` record/bean/block; `IngestionPropertiesTest` extends.
- `ingestion-service/src/test/.../MockSources.java` -- add `cashVoucherEnd(customer)` (last `lastSeq` read to end).
- `ingestion-service/src/test/.../FetchSourceForCustomerIT.java:115-121` -- wired = CARD+EFT+CASH_VOUCHER; unwired check uses `POS`.
- `ingestion-service/src/test/.../ScheduledIngestionIT.java` -- extend to voucher rows, cursors equal `cashVoucherEnd`, stability, emit-resume.
- `ingestion-service/src/test/.../EftSourceContractIT.java`, `adapter/out/source/eft/EftTransactionSourceTest.java` -- patterns for the new IT and unit test.
- `e2e-tests/src/test/.../WalkthroughIT.java:62-100,135-150` -- add voucher total (paged to end) and `CASH_VOUCHER` to allowed sources.
- `compose.yaml:~230`, `.env.example:~76`, `README.md` sources/endpoints section -- card+EFT only today.

## Tasks & Acceptance

**Execution:**
- [x] `mock-sources/.../mocks/cashvoucher/{CashVoucherEvent,CashVoucherEventStore,CashVoucherRecordFactory,CashVoucherMock,CashVoucherController}.java` -- implement the source per Always -- AC 1-2.
- [x] `mock-sources/src/test/.../cashvoucher/{CashVoucherContractTest,CashVoucherMockTest,CashVoucherEventStoreTest}.java`, `TestHttp.java` -- validate every response against the description (atlassian validator), read-to-end once in order, resume, unknown account, bad params, ids unique across customers, both event types and catalogue coverage, values scale 2, no 13-19 digit run -- AC 1-2.
- [x] `mock-sources/src/test/.../admin/AdminEmitTest.java`, `generator/GeneratorTest.java` -- voucher now accepted/generated -- keep suite truthful.
- [x] `ingestion-service/.../adapter/out/source/cashvoucher/{CashVoucherSourceSettings,CashVoucherTransactionSource}.java` -- adapter per Always -- AC 3-4.
- [x] `ingestion-service/.../config/{IngestionProperties,IngestionConfig}.java`, `application.yaml`, `compose.yaml`, `.env.example`, `IngestionPropertiesTest.java` -- wire it -- AC 5.
- [x] `ingestion-service/src/test/.../adapter/out/source/cashvoucher/CashVoucherTransactionSourceTest.java` -- matrix adapter rows, mapping, epoch→UTC, exact decimals, bad cursor, non-advancing/missing `lastSeq`, timeouts -- AC 4.
- [x] `ingestion-service/src/test/.../{MockSources,CashVoucherSourceContractIT,FetchSourceForCustomerIT,ScheduledIngestionIT}.java` -- contract IT against image (read to end, all normalise, both directions present, emit-resume, re-read same ids); scheduler asserts 25×3 rows, cursor per customer = end `lastSeq`, stable, emit-resume -- AC 5-7.
- [x] `e2e-tests/src/test/.../WalkthroughIT.java` -- expected = card + EFT + voucher; voucher present -- AC 8.
- [x] `README.md` -- document the voucher endpoint and that it is polled with card and EFT.

**Acceptance Criteria:**
- Given the mock, when `CASH_VOUCHER` is requested for a demo customer, then responses conform to the description, reading to the end yields each event once in arrival order, and shape/pagination differ from CARD and EFT.
- Given the voucher data, then it is synthetic, fixture-only, ids unique across customers, no full card number, and holds both purchases and redemptions with "cash voucher" in descriptions.
- Given the adapter, then it lives in `adapter.out.source.cashvoucher` with its own client and timeouts, and port, use case and other adapters are unchanged.
- Given a voucher event, when normalised, then `source=CASH_VOUCHER`, positive exact amount, currency, direction from `eventType`, `transactedAt` = epoch ms in UTC, `mcc` and `maskedCardRef` null.
- Given the scheduler fires, then every registered customer is polled for `CASH_VOUCHER` and its cursor row is inserted on first use, with no migration.
- Given repeated ingestion, then exactly one row per `(CASH_VOUCHER, source_txn_id)`.
- Given the packaged image, then `CashVoucherSourceContractIT` passes against it.
- Given the compose stack, when a demo customer calls `GET /transactions`, then the list includes their voucher transactions with `source` `CASH_VOUCHER`.

## Implementation Notes

- Port, use case, card/EFT adapters unchanged; no migration.
- "No 13-19 digit run" check applies to string fields only: `occurredAtEpochMs` is itself a 13-digit number by the description.
- Adapter reads JSON with `USE_BIG_DECIMAL_FOR_FLOATS` (deserialization + node feature) and `STRIP_TRAILING_BIGDECIMAL_ZEROES` off, so `500.00` stays `500.00`; integral `value` maps as e.g. `500`.
- An empty `events` page is `SourcePage.empty()` without checking `lastSeq`; with events, `lastSeq` must be an integral long above the cursor.
- `ScheduledIngestionIT` assertions grouped (`rowsPerSource`, voucher helpers) to stay under Sonar's S5961 limit.

## Spec Change Log

## Review Triage Log

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | verification-gap | Voucher yaml defaults asserted from hand copy, not real `application.yaml` | low | `IngestionPropertiesTest.yaml()` is a hand map; same pre-existing pattern as card/EFT (2.1 #1) | defer |
| 2 | blind | Per-customer kind coverage relies on 3 customers coprime with 8 kinds | low | Real (`floorMod(seq+seed,8)`); fixture fixed at 3 in `contracts`, and `eachCustomersSeedCoversEveryKind...` would fail loudly on change; fix needs per-customer counter | reject |
| 3 | blind+edge | Adapter trusts `lastSeq` without checking event `seq`s | low | Only if source violates its own description (`lastSeq` = highest returned); same stance as 2.1 #2/#8; fix adds guards | reject |
| 4 | blind | Test helpers ignore HTTP status | low | `MockSources.get` already throws on non-200 (false there); `TestHttp.readVouchersToTheEnd` uses `get` with no status check, so `voucherTotal(stranger).isZero()` passes on a 400 | patch |
| 5 | blind+edge | `WalkthroughIT.mockVoucherTotal` / `TestHttp` loops unbounded | low | Real only on regression; same as 2.1 #7; fix adds guard | reject |
| 6 | blind | Mock restart reissues `CV-` ids; new event can collide with another customer's stored id and be dropped | medium | Real: global `seq` ids restart at 1 while each customer's cursor sits at its own `lastSeq`; same class as EFT global ids; demo-only after mock restart | defer |
| 7 | blind | sprint-status `in-progress` vs spec `in-review` | false | Workflow syncs sprint status at step 5 | reject |
| 8 | blind | Spec has no recorded verification evidence | low | Fix edits this build's spec | reject |
| 9 | blind | `FetchSourceForCustomerIT` unwired check on POS breaks in 2.3 | low | 2.3 owns wiring POS and will rework the check, as 2.1→2.2 did | reject |
| 10 | blind | Missing-`lastSeq` failure test doesn't assert no URL/customer id | low | Confirmed `eventsWithoutALastSeqPastTheCursorFailTheFetch` checks only `CV-1`; one-line assertion | patch |
| 11 | blind | E2E checks voucher counts only, not shape | low | Mapping covered by adapter unit test and `ScheduledIngestionIT` labels/directions | reject |
| 12 | blind | Two mock tests ignore emit status | low | Confirmed `CashVoucherMockTest:80,231`; direct assertion | patch |
| 13 | blind | README lines over-wrap; `.env.example` alignment | low | Confirmed in diff; cosmetic direct correction | patch |
| 14 | edge | `value` like `1e999999999` → `toPlainString` builds a huge string (OOM, fails round) | low | Confirmed: `decimal()` calls `toPlainString` on any BigDecimal; Jackson length limit counts text, not exponent; direct bound in `decimal()` | patch |
| 15 | edge | Base URL without host passes settings validation | low | Same validation as card/EFT by spec; misconfig fails loudly per fetch | reject |

## Design Notes

`value` is a JSON number, so a default `readTree` yields a `DoubleNode`. Parse with a mapper that has `DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS` enabled (and keeps trailing zeros) so the amount text is the source's exact decimal; integral `value` (e.g. `500`) is still a number node and maps via its text. The cursor is the source's own `lastSeq` (source-wide), so a customer's cursor jumps over other customers' sequence numbers — expected, and `FetchSourceForCustomer` already refuses a non-advancing cursor.

## Verification

**Commands:**
- `docker compose build mock-sources && ./mvnw -q -pl mock-sources,ingestion-service -am verify` -- expected: green.
- `docker compose down -v && docker compose -f compose.yaml -f compose.e2e.yaml up --detach --build --wait && ./mvnw -q -pl e2e-tests -Pe2e verify` -- expected: green.
- `scripts/sonar-check.sh` -- expected: no new issues before push.
