---
title: 'Story 3.1: A customer can read the taxonomy'
type: 'feature'
created: '2026-11-20'
status: 'done'
route: 'dispatch'
baseline_commit: '6ec6f4c62e2936353f2d03392331d7fee8c8c066'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-3-context.md'
  - '{project-root}/_bmad-output/specs/spec-transaction-aggregation-api/category-taxonomy.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The fixed taxonomy exists only as a Markdown table in the spec: no service can seed it, and a customer cannot read which categories and codes exist.

**Approach:** Add the taxonomy as one JSON file in `contracts`; seed `query.category_group` and `query.category` from it by a query-api migration; serve it at `GET /categories` behind the usual token rules; commit the regenerated OpenAPI description.

## Boundaries & Constraints

**Always:**
- Story 3.1 of `epics.md` is the acceptance source. AD-1 (contracts holds data files, no shared domain code), AD-8, AD-10, AD-13 and the API convention row of the spine govern.
- The file holds 7 groups and 20 categories exactly as `category-taxonomy.md`, in its order; codes upper snake case; only `TRANSFERS` excluded from spend; `UNCATEGORISED` is the sole category of group `UNCATEGORISED`.
- The file is plain data reusable by `categoriser-service` (Story 3.2): each service parses it itself with Jackson; no loader class in `contracts`.
- The query-api migration creates `category_group` and `category` and no other table; the rows come from the file at migration time, never from literals in SQL.
- `GET /categories` (version 1) needs the same token as `/transactions` (else `401`/`403` problem bodies); the body is identical for every customer.

**Never:**
- No change to `ingestion-service`, `sprint-status.yaml`, the read model's columns, or `GET /transactions` (category names on transactions are Story 3.4). No categoriser tables (Story 3.2). No foreign key from `read_transaction.category_code` (Story 3.4 decides). No push, no PR.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Read | valid token, any customer | `200` `{"groups":[{"code","name","categories":[{"code","name","excludedFromSpend"}]}]}` in file order, 7 groups, 20 categories | N/A |
| Two customers | tokens for A and B | identical bodies | N/A |
| No / bad token | `GET /categories` | `401` `unauthenticated` problem | entry point |
| Token without `customer_id` | `GET /categories` | `403` `forbidden` problem | access-denied handler |
| Unsupported version | `API-Version: 2` | `400` `unsupported-api-version` | existing handler |
| File changes later | a name edited in the file | the next start re-seeds the tables; the comparison test stays green | migration re-runs on checksum change |

</frozen-after-approval>

## Code Map

- `contracts/src/main/resources/fixtures/demo-customers.json`, `contracts/src/test/.../DemoCustomerFixtureTest.java` -- precedent for a JSON data file with a `description` and its test; `SourceDescriptionsTest.read(path)` reads a classpath resource.
- `contracts/pom.xml` -- description lists the taxonomy among the contents; Jackson is test-scope only (keep it so).
- `query-api/src/main/resources/db/migration/V1__read_model.sql`, `V2__transaction_list_index.sql` -- next versioned migration is `V3`.
- Spring Boot 4.1.2 `FlywayAutoConfiguration` registers every `org.flywaydb.core.api.migration.JavaMigration` bean (Flyway 12.4.0); a `JavaMigration` with `getVersion() == null` and a non-null `getChecksum()` is a repeatable migration.
- `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- shape for a read query class (`@Repository`, `JdbcClient`); rest may call it directly (`ArchitectureRules.readEndpointsAreTheOnlyInboundUserOfOutbound`).
- `query-api/.../adapter/in/rest/TransactionsController.java` -- `@GetMapping(path, version = "1", produces = JSON)`, springdoc `@Operation`/`@Tag`.
- `query-api/.../config/OpenApiConfig.java` -- `RESPONSE_SCHEMAS` makes listed schemas' properties required; info description mentions only transactions.
- `query-api/src/test/.../ReadModelMigrationIT.java` -- asserts the exact table list and migration history; must accept the new tables and migrations.
- `query-api/src/test/.../TransactionsApiIT.java`, `ApiContext`, `TestTokens`, `QueryDatabase`, `OpenApiDocumentIT` -- API test scaffolding to reuse; `OpenApiDocumentIT` writes the generated description to `target/openapi/query-api.json` on a difference.
- `docs/openapi/query-api.json` -- committed description; regenerate.

## Tasks & Acceptance

**Execution:**
- [x] `contracts/src/main/resources/taxonomy/category-taxonomy.json` -- `{description, groups:[{code,name,categories:[{code,name,excludedFromSpend}]}]}` from `category-taxonomy.md` -- the single definition
- [x] `contracts/src/test/.../TaxonomyFileTest.java` -- 7 groups/20 categories with the Markdown table's names per group, unique upper-snake codes, only `TRANSFERS` excluded, `UNCATEGORISED` alone in its group -- AC 1
- [x] `contracts/pom.xml` -- description names the taxonomy file path
- [x] `query-api/src/main/resources/db/migration/V3__taxonomy.sql` -- `category_group(code pk, name, position)`, `category(code pk, group_code fk, name, excluded_from_spend, position)` with upper-snake and non-blank checks -- AC 2
- [x] `query-api/.../adapter/out/persistence/TaxonomySeed.java` -- `@Component` repeatable `JavaMigration` "taxonomy": parse the classpath file, upsert groups then categories with their file position, checksum = CRC32 of the file bytes; refuse (throw) if a table holds a code absent from the file -- AC 2
- [x] `query-api/.../adapter/out/persistence/TaxonomyQuery.java` -- read groups with their categories ordered by position -- AC 4
- [x] `query-api/.../adapter/in/rest/{CategoriesController,TaxonomyView}.java` -- `GET /categories` version 1; views `TaxonomyView(groups)`, `TaxonomyView.Group(code,name,categories)`, `TaxonomyView.Category(code,name,excludedFromSpend)` -- AC 4-5
- [x] `query-api/.../config/OpenApiConfig.java` -- new schemas required; info description mentions the taxonomy -- AC 6
- [x] `query-api/src/test/.../TaxonomyMigrationIT.java` -- tables equal the file in every code, name, group, flag and order (parsed independently in the test); the comparison reports a tampered row; re-running leaves rows unchanged -- AC 2-3
- [x] `query-api/src/test/.../CategoriesApiIT.java` -- matrix rows 1-5, body conforms to the committed description -- AC 4-5
- [x] `query-api/src/test/.../ReadModelMigrationIT.java`, `OpenApiDocumentIT.java` -- accept the new tables/migrations; assert `GET /categories` documented -- AC 2, 6
- [x] `docs/openapi/query-api.json` -- regenerated -- AC 6
- [x] `README.md` -- one line on `GET /categories` under the query-api walkthrough

**Acceptance Criteria:**
- Given the `contracts` module, when the taxonomy file is read, then it holds 20 categories in 7 groups with codes, display names and `excludedFromSpend` satisfying AD-8's rules.
- Given a fresh `query` schema, when query-api starts, then `category_group` and `category` exist, seeded from the file, and no other new table.
- Given the seeded tables, when any code, name, grouping or flag differs from the file, then `TaxonomyMigrationIT` fails.
- Given the build, when `OpenApiDocumentIT` runs, then the committed description includes `GET /categories`.

## Implementation Notes

- Implemented directly by the build agent (it was itself a delegated subagent); checkpoints 1 and step-05 approval were taken as delegated by the caller. `sprint-status.yaml` deliberately not edited (parallel worktree); `3-1-a-customer-can-read-the-taxonomy` should move to `review`.
- Views are three top-level records (`TaxonomyView`, `TaxonomyGroupView`, `TaxonomyCategoryView`) instead of nested `TaxonomyView.Group`/`.Category`: springdoc names schemas by simple class name, so nested `Group`/`Category` would give vague, collision-prone component names.
- `TaxonomySeed` has two public constructors: Spring uses the no-arg one (the `contracts` file); `TaxonomySeed(byte[])` lets `TaxonomyMigrationIT` show what a changed file does. Flyway history shows `3 taxonomy` (DDL) and a repeatable `taxonomy` row (version null).
- Sonar (S6829, S6912): the seed is declared by `config/TaxonomyConfig` rather than `@Component`, and its upserts run as two JDBC batches (groups first). `scripts/sonar-check.sh`: 0 issues on the changed files.
- Story 3.2 can copy the pattern: parse `taxonomy/category-taxonomy.json` with Jackson in its own seed; mind that repeatables run after versioned migrations (see Design Notes).

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | Group-code removal refusal untested (verification-gap) | medium | Verified: only a category row was planted. Patched: `aGroupCodeTheFileNoLongerHasStopsTheMigrationAndChangesNothing`. |
| 2 | Seed accepts duplicate codes, empty/non-array `categories`, blank names (blind, edge) | medium | Verified in `groups()`: duplicates upserted last-wins, empty group hidden by inner join. Patched: uniqueness, non-empty array, non-blank checks + unit cases. |
| 3 | Whitespace-only names pass `btrim(name) <> ''` (edge) | low | Verified: btrim strips spaces only. Patched to `name ~ '\S'` (V3 not yet released). |
| 4 | Codes not pinned; a code rename passes every test (blind) | medium | Verified: test pinned names only. Patched: `holdsThePinnedCodes`. |
| 5 | Failed seed rollback not asserted (blind) | low | Patched: removal tests assert `UTILITIES` name unchanged. |
| 6 | OpenApiConfig description line ~135 chars (blind) | low | Verified. Patched (rewrapped). |
| 7 | TaxonomyFileTest javadoc does not give the Markdown path (blind) | low | Patched (full path). |
| 8 | categoriser copy claimed but absent (blind) | false | The file/pom describe AD-8's design; categoriser seeding is Story 3.2 by intent. |
| 9 | No unique constraint on `position` (blind) | low | Positions only written by the seed, sequentially; a unique index would break mid-upsert swaps. Rejected. |
| 10 | Manual table edits or seed-logic changes not re-applied (blind) | low | Real but needs a manual DB edit or a seed change without file change; the drift IT runs on fresh schemas. Rejected (fix adds complexity). |
| 11 | No FK `read_transaction.category_code` → `category` (blind) | false | Excluded by frozen intent (Story 3.4 decides). |
| 12 | 400 description lists parameter codes `/categories` cannot produce (blind) | low | Pre-existing generic `OpenApiConfig` pattern. Rejected. |
| 13 | Taxonomy schemas lack descriptions/pattern/minItems (blind) | low | Cosmetic. Rejected. |
| 14 | No caching on static taxonomy (blind) | low | One small indexed join per request. Rejected. |
| 15 | No 406 / 403-conformance test for `/categories` (blind) | low | Shared handlers already covered by `TransactionsApiIT`; 403 covered by status test. Rejected. |
| 16 | Resource path and Group/Category records duplicated (blind) | low | Tests read the file independently on purpose; spine keeps contracts free of Java besides topics. Rejected. |
| 17 | Seed error messages lack position context (blind) | low | Messages now name the duplicate code / group; rest rejected. |
| 18 | Empty tables yield 200 with no groups (edge) | false | Flyway always runs the repeatable seed on start; unreachable without disabling Flyway. |
| 19 | Views not nested as spec Tasks said (edge, claim) | low | Deviation recorded in Implementation Notes; schema names clearer. No change. |

## Design Notes

Repeatable, file-driven seed instead of SQL literals: the file is the only definition (AD-8), and a later taxonomy edit re-seeds on the next release with no new migration (ADR 0009's "a release of both services"). Repeatables run after all versioned migrations, so a later versioned migration needing category rows on a fresh database would find none; Story 3.2 should seed its MCC map and keyword rules in a repeatable that sorts after the taxonomy one (e.g. descriptions `1 taxonomy`, `2 rules`) or avoid foreign keys to `category`. Codes are never removed (AD-8), hence the refusal rather than a delete. `position` keeps the Markdown order for the response; alphabetical order would put Cost of sales before Income.

## Verification

**Commands:**
- `./mvnw -pl contracts,query-api -am verify` -- expected: BUILD SUCCESS, all unit and integration tests pass
- `scripts/sonar-check.sh` -- expected: 0 issues
