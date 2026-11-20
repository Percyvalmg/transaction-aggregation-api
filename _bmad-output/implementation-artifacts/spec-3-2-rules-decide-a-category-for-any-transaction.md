---
title: 'Story 3.2: Rules decide a category for any transaction'
type: 'feature'
created: '2026-11-20'
status: 'done'
route: 'dispatch'
baseline_commit: 'b66385e0b0b49a9413ceb0bf0b6c3a124ec364cb'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-3-context.md'
  - '{project-root}/_bmad-output/specs/spec-transaction-aggregation-api/category-taxonomy.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `categoriser-service` is a skeleton: it has no taxonomy copy, no MCC map or keyword rules, and nothing that decides a category, so Story 3.3 has nothing to publish.

**Approach:** Migrations create and seed the categoriser's taxonomy copy (from the `contracts` file), `mcc_mapping`, `keyword_rule` and `ruleset_version` = 1. A framework-free, ordered `CategorisationStrategy` chain (MCC, keyword, fallback) decides `categoryCode` + `strategyId` + `rulesetVersion` for any transaction, built at start-up from the stored ruleset.

## Boundaries & Constraints

**Always:**
- Story 3.2 of `epics.md` is the acceptance source; AD-2, AD-7, AD-8, AD-13 govern.
- Taxonomy rows come from `taxonomy/category-taxonomy.json` at migration time (repeatable Java migration, checksum = file CRC32), never SQL literals; codes are never removed (seed refuses).
- MCC strategy applies only to a transaction with an `mcc`; keyword strategy only to one without; an `mcc` without mapping therefore reaches the fallback (`UNCATEGORISED`, `FALLBACK`). MCC compared as a string.
- Keyword match: case-insensitive, whole word (boundary = start/end or a char that is not a letter or digit); rules tried highest `priority` first (larger number wins, unique).
- The fallback is always last and always matches: never a null/empty category. Strategies declare an order; a documented slot ahead of the global rules is reserved for per-customer merchant rules (not built). Adding a strategy = registering an implementation.
- The categoriser's input holds no `source` and no customer type.
- `ruleset_version` rises by exactly one in any transaction that changes `mcc_mapping` or `keyword_rule` (database trigger), so any later rules migration raises it.
- Every rule's category code exists in `category`: no FK (rules are seeded by a versioned migration, which on a fresh schema runs before the repeatable taxonomy seed), so the loader refuses dangling codes at start-up and an IT asserts it.

**Never:**
- No Kafka listener, producer, Avro schema or topic (Story 3.3). No change to `query-api`, `ingestion-service`, `contracts`, `sprint-status.yaml`. No shared code with query-api. No logging of descriptions. No push, no PR.

## I/O & Edge-Case Matrix

| Scenario | Input | Expected |
|---|---|---|
| Mapped MCC | mcc `4814` | `TELECOMS_AND_INTERNET`, `MCC` |
| Leading zero | mcc `0742` | `PROFESSIONAL_SERVICES`, `MCC`; `742` has no mapping |
| Unmapped MCC | mcc `5945`, description "rent" | `UNCATEGORISED`, `FALLBACK` (keywords not consulted) |
| Keyword | no mcc, "Mzansi Property \| Monthly RENT" | `RENT_AND_PREMISES`, `KEYWORD` |
| Not a whole word | no mcc, "parent company" | not rent |
| Two rules | "Terminal rental fee" (`fee` above `rental`) | `BANK_FEES_AND_INTEREST` |
| Nothing matches / null description | no mcc | `UNCATEGORISED`, `FALLBACK` |
| Every result | any | carries the stored `rulesetVersion` |

</frozen-after-approval>

## Code Map

- `categoriser-service/src/main/resources/db/migration/` -- empty (`.gitkeep`); first versioned migration is `V1`.
- `query-api/.../adapter/out/persistence/TaxonomySeed.java`, `config/TaxonomyConfig.java`, `V3__taxonomy.sql` -- the pattern (repeatable `JavaMigration` bean, `getVersion()==null`, CRC32 checksum). Re-implement compactly (jsonb SQL), do not copy: Sonar new-code duplication gate 3%.
- `categoriser-service/src/test/.../ArchitectureRules.java` -- layering; domain/application framework-free; contracts only in adapters/config.
- `categoriser-service/src/test/.../PlatformIT.java` -- container setup on compose images + init script (copy shape for new IT, keep small).
- `mock-sources/.../card/CardRecordFactory.java` (MCCs 4814, 5541, 5542, 5300, 5251, 7538, 4511, 7011, 5812, 0742, 5945), `eft/EftRecordFactory.java`, `pos/PosRecordFactory.java`, `cashvoucher/CashVoucherRecordFactory.java` + ingestion `description(...)` builders (`"counterparty | reference"`, `"Cash voucher purchase | outlet"`) -- rules must spread these over several groups, 5945 uncategorised (Story 3.5).

## Tasks & Acceptance

**Execution:**
- [x] `categoriser-service/src/main/resources/db/migration/V1__taxonomy.sql` -- `category_group`, `category` (FK to group), code domain type
- [x] `.../V2__rules.sql` -- `mcc_mapping(mcc pk '^[0-9]{4}$', category_code)`, `keyword_rule(keyword pk lower-case, category_code, priority unique)`, single-row `ruleset_version` = 1, seed rows (no literal repeated 3 times), then the raise trigger
- [x] `.../adapter/out/persistence/TaxonomySeed.java` + `config/CategorisationConfig.java` -- repeatable seed bean; ruleset, strategy and chain beans
- [x] `.../domain/` -- `CategoryCode`, `StrategyId`, `TransactionToCategorise`, `CategoryMatch`, `Categorisation`, `CategorisationStrategy`, `StrategyOrder`, `MccStrategy`, `KeywordRule`, `KeywordStrategy`, `FallbackStrategy`, `CategorisationChain`, `Ruleset`
- [x] `.../application/RulesetRepository.java`, `.../adapter/out/persistence/JdbcRulesetRepository.java` -- load current ruleset, refuse dangling codes
- [x] `src/test/.../domain/*Test.java` -- matrix rows, chain order, extra strategy, no `source` in input
- [x] `src/test/.../RulesMigrationIT.java` -- tables equal file + tamper detected, rule codes exist, version 1, trigger raises once per transaction, loader refuses dangling code, mock data spread across groups
- [x] `categoriser-service/pom.xml` -- description

**Acceptance Criteria:**
- Given a fresh `categoriser` schema, when the service starts, then the five tables exist, the taxonomy equals the file, and `ruleset_version` is 1.
- Given a rules change in a transaction, when it commits, then `ruleset_version` is one higher.

## Implementation Notes

- Implemented directly by the build agent (itself a delegated subagent), as in Story 3.1; checkpoint 1 and step-05 approval taken as delegated by the caller. `sprint-status.yaml` not edited: `3-2-rules-decide-a-category-for-any-transaction` should move to `review`.
- `TaxonomySeed` is not a copy of query-api's: PostgreSQL reads the file as `jsonb` (`jsonb_array_elements ... with ordinality`) and upserts in two statements; types, domains and `ON CONFLICT` reject a missing, mistyped or repeated value. Domains `taxonomy_code`/`display_name` hold each check regex once (plsql:S1192).
- Rule seeds name each category literal once (`unnest` of an array per category); keyword priority = row priority minus position in the row.
- `raise_ruleset_version()` is `set search_path from current`, so a change made under another search path (an admin session) also raises the version.
- `CategoriserDatabase` test helper added; `PlatformIT` now uses it (no repeated container block in the new IT).
- `RulesMigrationIT.aLaterMigrationThatChangesTheRulesRaisesTheVersion` applies `src/test/resources/db/it-rules-change/V900__map_toy_stores.sql` through Flyway: version 1 -> 2, 5945 then maps.

## Spec Change Log

## Review Triage Log

| # | Finding (layer) | Verdict | Evidence / route |
|---|---|---|---|
| 1 | Fallback `UNCATEGORISED` never checked against the taxonomy (blind) | medium | Verified: `DANGLING` covered rule tables only. Patched: `DANGLING` also requires `UNCATEGORISED`; IT case deletes it. |
| 2 | Padded/malformed MCC skips keywords and falls back (blind, edge) | false | By AC: "an `mcc` that has no mapping" is `FALLBACK` and keywords are not consulted; ingestion stores `mcc` as `CHAR` from the card source; spec matrix row `742`. |
| 3 | DB keyword check stricter than the matcher (blind) | low | Deliberate: stored keywords are lower-case alnum words so two rules cannot differ by case or punctuation. Rejected. |
| 4 | Phrase keywords need exactly one space (blind) | low | Real for `own  account`; no mock or source sends it. Fix adds normalisation. Rejected. |
| 5 | Running instances keep an old ruleset/version after a rules change (blind) | medium | Real by design (rules read at start-up; change = release). Patched start-up log of the loaded version; deferred (re-categorisation / reload is an open spine question). |
| 6 | Seed checksum ignores seed SQL changes (blind) | low | Same as query-api's accepted pattern; a seed change without file change is rare. Rejected. |
| 7 | "Changes nothing" not observed: autocommit helper (blind, edge, gap) | medium | Verified. Patched: repeated-code and removed-code cases now run through Flyway with a renamed group; asserts the group rename is rolled back. |
| 8 | Repeated-code test asserts PG message text and fragile replaceFirst (blind) | low | Patched: asserts SQLState `21000` and that the tampering applied. |
| 9 | `@AfterEach` version reset hides side effects; version==1 trivially true (blind) | low | Isolation by design; the trigger is asserted directly. Rejected. |
| 10 | V900 dividend deletion unchecked (blind) | low | Patched: dividend before/after assertion. |
| 11 | No metrics/logs of fallback outcomes or loaded version (blind) | medium | Version log patched; outcome metrics deferred (Epic 7 observability, alongside Story 3.3 logging rules). |
| 12 | Group count hard-coded to 7 (blind) | low | Patched: `isNotEmpty()`; structural equality covers the rest. |
| 13 | No Flyway re-run on a changed file / unchanged start (gap) | medium | Patched: `anUnchangedFileRunsNothingAndAChangedFileIsCopiedOnTheNextMigrate`. |
| 14 | Removed-code guard tested for groups only (gap) | medium | Patched: parameterised over group and category. |
| 15 | Dangling refusal tested for mcc only (gap) | medium | Patched: keyword_rule and fallback cases. |
| 16 | Truncate triggers untested (gap) | low | Patched (cheap): truncate inside a rolled-back transaction raises to 2. |
| 17 | Plug-in strategy returning null Optional -> NPE (edge) | low | A contract violation fails loudly; no strategy can reach it. Rejected. |
| 18 | Group with empty `categories` accepted by the seed (edge) | low | `contracts` `TaxonomyFileTest` guards the file. Rejected. |
| 19 | Sonar: S2259 nullable `single()`, S2095 statement leak, S5998 regex (sonar-check) | medium | Patched: `optional().orElseThrow`, statements in try-with-resources, possessive regex. |

## Design Notes

Ordered slots (`StrategyOrder`): 100 per-customer merchant rules (reserved), 200 MCC, 300 keyword; fallback `Integer.MAX_VALUE`, appended by the chain itself. Duplicate orders are refused. The ruleset is read once at start-up: rules change only by migration, i.e. a release. Trigger: row-level on insert/update/delete plus statement-level on truncate, `update ruleset_version set version = version + 1, raised_in = pg_current_xact_id() where raised_in is distinct from pg_current_xact_id()`.

## Verification

**Commands:**
- `./mvnw -pl categoriser-service -am verify` -- BUILD SUCCESS
- `scripts/sonar-check.sh` -- 0 issues
