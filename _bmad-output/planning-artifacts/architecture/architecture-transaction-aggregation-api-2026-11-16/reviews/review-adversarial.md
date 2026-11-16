# Adversarial review — ARCHITECTURE-SPINE.md

Date: 2026-11-16. Reviewed: spine (draft), SPEC.md, category-taxonomy.md, stack.md, SPIKE-01.
Premise: five builders (ingestion-service, categoriser-service, query-api, mock-sources, contracts) obey every AD to the letter and never talk.

## Verdict

Not yet safe to hand out. The event pipeline's state rules (AD-3, AD-4, AD-6, AD-7, AD-9) are tight. The holes sit at the edges the spine treats as obvious: the source contract between mock-sources and ingestion, demo identity, Kafka client settings that no AD names, the DLT rule, and shared files that no unit owns. Four of them break the spec's success signal on first `docker compose up`.

Severity: critical = system does not work end to end or loses data silently; high = wrong results or stuck state in normal operation; medium = wrong under deploy skew, replay or demo conditions; low = ambiguity with small blast radius.

---

## Critical

### H1 — Nobody owns the four source contracts (AD-1, AD-12)

- **Units:** mock-sources, ingestion-service.
- **What each builds:** mock-sources invents four paths, payload shapes, pagination schemes, a customer filter parameter and an admin endpoint. Ingestion invents four adapters against the formats it imagines. AD-12 says only "distinct payload shapes and pagination schemes, each filtered by customer".
- **Why both comply:** AD-12 fixes the port (`TransactionSource`) and the count of endpoints, not one path, field or parameter. No file is named as the contract.
- **Failure:** adapters and mocks do not match on anything. The AD-12 safety net ("each adapter's contract test runs against `mock-sources` itself") cannot be built as written either:
  - AD-1 forbids a service module depending on another service module, so ingestion cannot put mock-sources on its test classpath.
  - The CI row orders "tests, then image build", so no mock-sources image exists when ingestion's ITs run.
  Each builder resolves this differently (stub with WireMock, build the image inside the test, break AD-1), and a WireMock stub re-creates the drift AD-12 claims to prevent.
- **Closing rule:** mock-sources owns one OpenAPI file per source (path, payload, pagination, customer parameter, error shapes, admin endpoint) written before either side codes; ingestion adapters are built from those files; AD-1 gains an explicit exception "ingestion may depend on `mock-sources` in test scope only" (or CI builds the mock image before tests) and AD-12 names which.

### H2 — Dedupe key scope lets one customer's data erase another's (AD-3, AD-12)

- **Units:** mock-sources, ingestion-service.
- **What each builds:** mock-sources generates source transaction ids per customer (`TXN-0001…` for each customer, or a per-customer sequence). Ingestion enforces unique `(source, source_txn_id)` with `ON CONFLICT DO NOTHING`.
- **Why both comply:** AD-12 only says mocks are "filtered by customer"; AD-3 states the key exactly as built.
- **Failure:** customer B's `CARD/TXN-0001` conflicts with customer A's. The insert is silently skipped, no outbox row is written, and the cursor still advances in the same transaction. B's transactions are lost permanently with no error, metric or DLT entry.
- **Closing rule:** either state in the source contract that `source_txn_id` is unique per source across all customers, or make the canonical key `(source, customer_id, source_txn_id)`; pick one in AD-3.

### H3 — Demo identity has three definers and no owner (AD-10, Environments)

- **Units:** ingestion-service (customer registry seed), mock-sources (seeded data per customer), whoever writes the Keycloak realm import (no unit owns it), query-api.
- **What each builds:**
  - Customer ids: registry seeds UUIDs (Ids convention), mock seeds `CUST-001`, realm users get whatever the realm author picks for the `customer_id` attribute.
  - Audience: ingestion expects `aud=ingestion-service`, query-api expects `aud=query-api` or `txagg-api`; a default Keycloak access token carries `aud=account` unless an audience mapper is added.
  - Issuer: one service sets `issuer-uri=http://keycloak:8080/realms/…` (compose network name), the reviewer's token is issued by `http://localhost:8080/…`.
  - `customer_id` is not a default Keycloak claim; it needs a protocol mapper that nobody is told to write.
- **Why all comply:** AD-10 says "same configuration keys" (not which keys or values), "validate audience" (not which), "registry uses the same `customer_id` values" (not what they are or who is authoritative).
- **Failure:** the README token gets `401` from one or both services, or `200` with an empty list because the token's customer has no registry row and no mock data. The spec's success signal fails.
- **Closing rule:** AD-10 names the realm, the single audience value both services require, the exact property keys (`spring.security.oauth2.resourceserver.jwt.issuer-uri` / `jwk-set-uri` / `audiences`), the issuer URL as seen by tokens and by containers, the `customer_id` mapper, and one fixture file of demo customer UUIDs that the realm import, the ingestion seed and the mock seed all read; one unit owns the realm file.

---

## High

### H4 — Kafka client settings no AD fixes (AD-4, AD-5, AD-6)

- **Units:** ingestion-service, categoriser-service, query-api.
- **What each builds, all compliant:**
  - `auto.offset.reset`: left at the Kafka default `latest`. On first start, ingestion's scheduler and relay publish before the categoriser's or query-api's group first joins; those events are never consumed. Transactions stay `PENDING` forever or never appear.
  - Group id: both consumers of the ingested topic choose the same id (for example `txagg`); they then split partitions and each sees a subset.
  - Key serialisation: AD-5 says the key "is always `customerId`", not how it is encoded. Ingestion uses `StringSerializer`; the categoriser reuses the Apicurio Avro serde for keys. query-api has one key deserialiser for both topics and fails every record on one of them.
  - Apicurio wire format: id in headers versus in payload, and id type, are per-client properties. A producer and consumer that differ fail deserialisation on every record.
- **Failure:** events skipped, halved or all sent to the DLT, with every service individually correct.
- **Closing rule:** add a Kafka convention row: group id `txagg.<service>`, `auto.offset.reset=earliest`, key = canonical lower-case UUID string via `StringSerializer`/`StringDeserializer`, and the exact Apicurio serde properties (id location, artifact strategy, auto-register on producers only).

### H5 — "DLT and move on" turns outages into permanent stuck state (AD-6)

- **Units:** categoriser-service, query-api.
- **What each builds:** bounded retries then `<topic>.dlt` for any exception, as AD-6 says.
- **Why both comply:** AD-6 does not separate transient failures from poison events, names no owner for redrive, and gives one DLT name per topic.
- **Failure:**
  - A PostgreSQL or registry outage longer than the retry budget dumps every event in that window to the DLT. Each skipped ingested event in the categoriser means no categorised event ever, so query-api shows `PENDING` forever. Each skipped event in query-api means a missing or uncategorised row. Nothing replays the DLT.
  - Both consumers of the ingested topic write to the same `txagg.transaction.ingested.v1.dlt`; a redrive cannot tell whose failure it was and would re-feed both.
  - Spec CAP-6 ("never null") is met on paper while the customer sees a permanent "awaiting categorisation".
- **Closing rule:** only non-retryable failures (deserialisation, validation) go to a DLT named `<topic>.<consumer-group>.dlt`; infrastructure failures retry without limit and block the partition; the categoriser never dead-letters a deserialisable event (the fallback strategy always yields `UNCATEGORISED`).

### H6 — Cursor semantics versus late data (AD-3, AD-12, CAP-9)

- **Units:** mock-sources, ingestion-service.
- **What each builds:** one mock paginates by transaction time (`from`/`to` or "after timestamp"), a natural "distinct pagination scheme". The adapter stores the last `transactedAt` as the cursor. The failure-injection or seed adds a late record with an earlier `transactedAt`.
- **Why both comply:** AD-3 says "from its cursor"; AD-12 says "next cursor". Neither says what a cursor orders by.
- **Failure:** the late record sits behind the cursor and is never fetched. CAP-9's "a transaction arriving late for a past day changes that day's totals" cannot pass, and real records can be lost at page boundaries when several share one timestamp.
- **Closing rule:** every source's cursor is opaque to ingestion and ordered by the source's arrival sequence, never by transaction time; a record added later always appears after every previously issued cursor.

### H7 — The categorised event's copy of the transaction is not required to be faithful (AD-5, AD-6)

- **Units:** categoriser-service, query-api (and contracts).
- **What each builds:** the categoriser builds the categorised event field by field. It may emit a normalised description (trimmed, upper-cased for keyword matching), drop a field it does not use, or set `occurredAt`/`eventId` either by copying or afresh. query-api, per AD-6, inserts from whichever event arrives first and makes "no change" on the other.
- **Why both comply:** AD-5 says both events "carry the full canonical transaction"; it does not say the categoriser's copy must equal ingestion's. AD-6 mandates first-writer-wins on the transaction fields.
- **Failure:** read-model content depends on arrival order. The same pipeline gives different descriptions (and search results) on different runs. Under schema evolution it is worse: ingestion adds a defaulted field, the not-yet-redeployed categoriser reads with its old schema and emits the default; rows created categorised-first hold the default permanently because the later ingested event is "no change".
- **Closing rule:** contracts defines one `CanonicalTransaction` Avro record embedded by both events; the categoriser copies it unmodified; additive schema changes deploy consumers first (query-api, categoriser, then ingestion). State what `eventId` and `occurredAt` mean on the categorised event (new id, time of categorisation).

### H8 — Shared infrastructure files have five editors and no owner (AD-1, AD-2, AD-5, Structural Seed)

- **Units:** all five.
- **What each builds:** each builder adds its own block to `compose.yaml`, the root `pom.xml`, `Dockerfile`, `.env.example` and CI. Concretely divergent:
  - PostgreSQL roles and schemas: AD-2 gives each role privileges on its own schema only, so no service role can create its schema or role. Someone must write an init script; three builders write three, or each grants itself `CREATE` on the database, breaking AD-2.
  - Topics: nobody is told to create them. One relies on broker auto-create (1 partition), another declares `NewTopic` with 6; Spring's `KafkaAdmin` then raises the partition count on a live topic and customers change partition mid-stream.
  - Registry compatibility: AD-5 demands `BACKWARD` on each artifact; no unit sets the rule, so it is not enforced.
  - End-to-end test (CAP-11 single trace, CAP-12 start-up) belongs to no unit.
- **Failure:** compose does not start, or starts with ordering and compatibility guarantees silently absent.
- **Closing rule:** name a platform unit (or extend `contracts`) as sole owner of root pom, Dockerfile, compose, `.env.example`, realm import, the PostgreSQL init script (roles, schemas), topic declarations with partition counts, the registry compatibility rule and the end-to-end test; broker auto-create is off.

---

## Medium

### M1 — Taxonomy copies out of step at deploy time (AD-8)

- **Units:** categoriser-service, query-api, contracts.
- **Builds:** both seed from the file by migration with a drift test. The categoriser ships first with a new category code; query-api's copy has a foreign key from read model and rollups to its category table.
- **Complies:** AD-8's test is per service at build time; nothing orders deploys or says what query-api does with an unknown code.
- **Failure:** categorised events with the new code fail in query-api, retry, and are dead-lettered (see H5): those transactions stay `PENDING`.
- **Also unowned:** the file's format; the code of each category (spec gives names only); the group of `UNCATEGORISED` (taxonomy shows none), which decides whether an inner join in "group totals" drops it; which categories carry `excludedFromSpend` besides Transfers.
- **Closing rule:** taxonomy changes are add-only and query-api is deployed before the categoriser; the spine lists the 20 codes, the group for `UNCATEGORISED`, and the `excludedFromSpend` set.

### M2 — Re-categorisation is deferred as "internal to the categoriser" but is not (Deferred, AD-6, AD-2)

- **Units:** categoriser-service, ingestion-service, whoever sets topic retention.
- **Builds:** the categoriser holds no per-transaction state and may not read ingestion's tables, so its only way to re-categorise is to re-read the ingested topic from the start. Retention is deferred as "deployment tuning" and defaults to seven days.
- **Failure:** after a ruleset change, transactions older than retention can never be re-categorised; the `rulesetVersion` guard in AD-6 has nothing to act on. A fresh categoriser database restarts `rulesetVersion` at 1 while query-api holds higher values, so every later categorisation of an existing row is ignored. CAP-7's "re-categorisation does not revert it" has no trigger to test against.
- **Closing rule:** fix now: the ingested topic is retained without limit with `cleanup.policy=delete` (never compacted, since the key is the customer), re-categorisation is a replay of that topic by the categoriser, and `rulesetVersion` is a constant shipped in the categoriser's migrations, never reset.

### M3 — Source field semantics are decided twice (AD-12, Money and Time conventions, spec card-number constraint)

- **Units:** mock-sources, ingestion-service.
- **Builds and failures:**
  - Time: a mock emits local time with no offset meaning Johannesburg; the adapter assumes UTC. A 23:30 transaction lands on the next business date in query-api's rollups. `txagg.business-zone` exists only in query-api.
  - Direction: the POS mock emits settlements from the merchant's point of view; the adapter maps positive to `DEBIT`. Income becomes spend.
  - Card reference: the mock, "behaving like a real downstream system", emits a full PAN and the adapter masks it. AD-5 only bans full numbers in events; the spec bans them anywhere in the system. The masked format is unspecified, so query-api cannot rely on it for display or search.
- **Closing rule:** the per-source contract (H1) states the time zone or offset of every timestamp, the sign convention relative to the customer, and that card data is already masked as `<first6>******<last4>` (or last four only) at the mock.

### M4 — Demo data and categoriser rules are built blind to each other (AD-7, AD-8, AD-12)

- **Units:** mock-sources, categoriser-service, ingestion-service.
- **Builds:** the mock invents merchants, references and MCCs; the categoriser invents its MCC map and keywords; ingestion decides which source field becomes `description` and whether POS records carry `mcc`.
- **Failure:** almost everything categorises as `UNCATEGORISED`. The system is correct and the success signal ("reads categorised transactions and correct aggregates") is hollow. MCC type is also open: an integer field turns `0742` into `742` and misses a string-keyed map.
- **Closing rule:** contracts holds a small demo-merchant fixture (description, MCC as a 4-character string, expected category code) that the mock seed and the categoriser's rule tests both use.

---

## Low

- **L1 (AD-10, AD-3):** a valid token whose `customer_id` is not in the ingestion registry: `POST /syncs` behaviour is undefined (404, 403, auto-register) while query-api answers `200` empty. Rule: state one response.
- **L2 (AD-5):** `source` and `direction` as Avro enums: adding a symbol passes `BACKWARD` but breaks consumers still on the old schema. Rule: enums carry a default symbol, or these fields are strings.
- **L3 (AD-3, AD-11):** scheduler and sync run the same unit concurrently for one `(source, customer)`; the sync inserts nothing, has no outbox rows, and reports complete while the scheduler's rows are unpublished. Rule: the unit takes a row lock on the cursor; sync completion is defined on the source cursor's rows, not on rows the sync inserted.
- **L4 (Environments, API convention):** behind the ALB, `/v3/api-docs`, `/swagger-ui` and `/actuator` of ingestion are unreachable or clash with query-api's. Ingestion's `/syncs` timestamps need the business-zone offset but the property is defined as query-api's. Rule: prefix docs paths per service; make `txagg.business-zone` a shared key.
- **L5 (AD-5):** "generated from `contracts`" does not say whether classes are generated once in the contracts jar or per service with each service's plugin settings (decimal logical type, string type). Rule: generated once, in `contracts`.

---

## Checked and found sound

- Either-order arrival of ingested and categorised, redelivery, and override versus categorised: AD-6 and AD-7 give one owner and a state-based table; rollup adjustment in the same transaction (AD-9) makes redelivery safe provided query-api locks the row, which is internal to one unit.
- Categoriser produce-then-commit (AD-4): duplicates only, absorbed by AD-6.
- Outbox relay versus store (AD-3, AD-4): validated by SPIKE-01 tests 5, 8 and 9.
- Money shape, id type, topic names, status and source enum spellings: fixed by conventions.
