# Epic 3 Context: Transactions are categorised

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

A customer sees each transaction gain a category from a fixed, two-level taxonomy shortly after it appears, and can read that taxonomy through the API. A categorisation outage delays categories but never hides a transaction: with the categoriser stopped, new transactions still appear as awaiting categorisation (`PENDING`), never as `UNCATEGORISED`. Rules are global and data-driven (MCC for a transaction with a merchant code, keywords otherwise), and new strategies plug in without editing existing ones. Stories 3.1 to 3.3 (lane B: `query-api` taxonomy, `categoriser-service`) may run alongside Epic 2; they join the rest of the pipeline at 3.4 and 3.5.

## Stories

- Story 3.1: A customer can read the taxonomy
- Story 3.2: Rules decide a category for any transaction
- Story 3.3: Every ingested transaction gets a categorised event
- Story 3.4: A customer sees categories on their transactions
- Story 3.5: A categoriser outage delays categories, not visibility

## Requirements & Constraints

- Taxonomy: 20 categories in 7 groups, oriented to small-business bookkeeping (Income, Cost of sales, Operating, Financial, Statutory, Movements, Uncategorised). Customers cannot add categories. Codes are upper snake case, stable, never renamed or reused. Only `TRANSFERS` is excluded from spend. `UNCATEGORISED` is a real category meaning no rule matched, and the only category of the group `UNCATEGORISED`.
- `GET /categories` returns every group (code, display name) with its categories (code, display name, `excludedFromSpend`), identical for every customer, behind the same token rules as every other endpoint. A client uses it to choose a valid override category later.
- Categorisation: a transaction with an `mcc` uses the MCC strategy; without one, keyword rules. An `mcc` without a mapping is `UNCATEGORISED` and does not fall through to keywords. MCC is a four-character string (`0742`, not a number). Keywords match whole words, case-insensitively, in explicit priority order; first match wins. `strategyId` is `MCC`, `KEYWORD` or `FALLBACK`. Nothing branches on `source` or a customer type. Every result carries the current `rulesetVersion`; a migration changing rules raises it.
- Events carry category codes, never names. The categorised event embeds the consumed `CanonicalTransaction` unmodified and adds `eventId`, `occurredAt`, `categoryCode`, `strategyId`, `rulesetVersion`.
- The categoriser keeps no per-transaction state and has no outbox; it commits the offset only after the produce is acknowledged. Undeserialisable or invalid records go to a dead-letter topic; infrastructure outages retry without limit.
- Read model: status `PENDING`, `CATEGORISED` or `OVERRIDDEN`. Ingested and categorised events of one transaction apply in either order to the same row; a lower `rulesetVersion` never overwrites a higher one; `OVERRIDDEN` is never changed by an event.
- Logs and span attributes from categorisation carry only ids, `source` and category codes, never the description.
- Errors are RFC 9457 problem details, including `401` and `403`.

## Technical Decisions

- **Taxonomy is a file, copied by migration:** one file in `contracts` (group code, category code, display names, `excludedFromSpend`). `categoriser-service` and `query-api` each seed their own `category_group` and `category` tables from it by their own migration, and each has a test that fails when its tables differ from the file. Only query-api resolves display names. MCC map and keyword rules are private to the categoriser.
- **No shared code:** `contracts` holds only Avro schemas, topic-name constants, the shared Kafka properties file, the taxonomy file, the source API descriptions and the demo fixture. Each service parses the taxonomy file itself. A service depends on `contracts` and no other service module.
- **Schemas per service:** one PostgreSQL role and schema per service, own Flyway history, no cross-schema SQL, foreign key or view. Tables and columns snake case, singular names.
- **Layering (ArchUnit-enforced):** packages `domain`, `application`, `adapter.in`, `adapter.out`, `config` under `com.percyvalmasuku.txagg.<service>`. `domain`/`application` import no Spring Web, Kafka, JDBC, JPA or Resilience4j. In query-api, read endpoints may call a query class in `adapter.out.persistence` directly; writes go through `application`.
- **Strategy chain (categoriser):** ordered `CategorisationStrategy` implementations, first match wins, fallback last; a reserved slot ahead of the global rules for per-customer merchant rules (not built).
- **Topics:** `txagg.transaction.categorised.v1` declared by the categoriser (its sole producer); dead-letter topics `<topic>.<group>.dlt` declared by their consumer. Consumer groups `txagg.categoriser`, `txagg.query`. Shared Kafka properties from `contracts`, no key overridden.
- **API conventions:** no version in paths; `API-Version` header, absent means `1`. JSON camel case. The committed `docs/openapi/query-api.json` must equal what springdoc generates.
- **Tests:** unit tests end in `Test` and use no container; integration tests end in `IT` and use Testcontainers with the compose images and the shared PostgreSQL init script; API tests use signed test tokens; cross-service checks live in `e2e-tests` against compose.

## Cross-Story Dependencies

- 3.1 and 3.2 are independent; both read the same taxonomy file in `contracts` (added by 3.1). 3.2's MCC map and keyword rules must reference only codes in that file.
- 3.3 needs 3.2's rules; 3.4 needs 3.3's event and 3.1's taxonomy tables (to resolve names on `GET /transactions`); 3.5 needs everything, plus Epic 2's mock data being categorisable into several categories across more than one group, with at least one `UNCATEGORISED`.
- Epic 4 aggregates join rollups to the query-api taxonomy copy (group totals, `excludedFromSpend`). Epic 5 overrides must name a code in that copy.
