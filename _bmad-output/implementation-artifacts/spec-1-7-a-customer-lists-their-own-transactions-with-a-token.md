---
title: 'Story 1.7: A customer lists their own transactions with a token'
type: 'feature'
created: '2026-11-17'
status: 'done'
route: 'dispatch'
baseline_commit: '2820b5f1a3f158806096248c90188051ed297cfd'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Transactions sit in `query.read_transaction` but no customer can read them: `query-api` has no endpoint, no security, and Keycloak has no realm.

**Approach:** Import a `txagg` realm into Keycloak; make `query-api` an OAuth2 resource server whose `GET /transactions` (header-versioned) lists only the token's customer's transactions by keyset pagination; render every error as an RFC 9457 problem with a listed `urn:txagg:problem:<code>`; publish a springdoc description committed under `docs/openapi` and checked by a test.

## Boundaries & Constraints

**Always:**
- Story 1.7 of `epics.md` (lines 702-774) is the acceptance source; every criterion applies. AD-10 (identity, tenancy), AD-13 (rest may call a query class in `adapter.out.persistence` directly), AD-15 (one realm file under `infra/keycloak`) and the API convention row of the spine govern.
- Resource server via the three Boot properties only: `jwk-set-uri` ← `txagg.auth.jwk-set-uri`, `issuer-uri` ← `txagg.auth.issuer-uri`, `audiences: txagg-api`. Compose: `http://keycloak:8080/realms/txagg/protocol/openid-connect/certs` and `http://localhost:${KEYCLOAK_PORT:-8180}/realms/txagg`. No `JwtDecoder` bean overridden in main or test code.
- Public without a token: `/actuator/health/liveness`, `/actuator/health/readiness`, `/v3/api-docs/**`, `/swagger-ui.html`, `/swagger-ui/**`. Everything else needs a valid token **and** a `customer_id` claim that parses as a UUID (else `403`).
- The customer id is read only from the `customer_id` claim; no request parameter, header or body is ever read for it.
- Problem bodies everywhere (security entry point, access-denied handler, every MVC exception including Spring's own 400/404/405/406/415/500, and the Actuator exposure filter's 404): `Content-Type: application/problem+json`, `type` = `urn:txagg:problem:<code>`, a fixed `title`/`detail` per code that never contains a request value. Every code is listed once in `docs/problem-types.md` with its status and meaning; a test fails when a code used in code is not listed or vice versa.
- `spring.mvc.apiversion.use.header: API-Version`, `default: 1`, `supported: 1`; handler mapped `@GetMapping(path = "/transactions", version = "1")`.
- List: `limit` default 50, 1..200; `cursor` opaque (base64url of `transactedAt` with full microsecond precision + `id`); SQL `where customer_id = ? and (transacted_at, transaction_id) < (?, ?) order by transacted_at desc, transaction_id desc limit limit+1`. `V2__transaction_list_index.sql` adds only `read_transaction (customer_id, transacted_at desc, transaction_id desc)`.
- Item JSON (camel case, nulls written, not omitted): `id`, `source`, `amount` (decimal string), `currency`, `direction`, `transactedAt` (ISO 8601 at the `txagg.business-zone` offset), `description`, `maskedCardRef`, `categorisationStatus`, `category`, `group`.
- Realm users' passwords are not committed: the realm file references an environment variable that compose fills from `.env` (`:?` required, like every other password); `.env.example` gets a throwaway value. Usernames, emails and names are synthetic (`example.invalid`).
- New `txagg.*` properties are env vars in `.env.example` and passed by `compose.yaml`. Logs carry only `transactionId`, `customerId`, `eventId`, `source`; never a token.

**Never:**
- No README walkthrough, no `e2e-tests` token call, no fixture/realm/registry cross-check in `e2e-tests` (all Story 1.8). No single-transaction, filter, search or category endpoint (Epics 3, 5). No security in `ingestion-service` (Epic 6). No change to the projection path of 1.6. No push to `main`, no force push.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Tenancy | A has 3 rows, B has 2; token A; `?customerId=<B>` | A's 3 rows only | N/A |
| Paging | 7 rows for A, two share `transactedAt`; `limit=3` | pages 3,3,1; desc by time then id; last `nextCursor` null; every row once | N/A |
| Row arrives mid-paging | new row newer than page 1 inserted before page 2 | page 2 continues after page 1's last row; no duplicate | N/A |
| No token / expired / wrong `aud` / bad signature | any protected path | `401` `urn:txagg:problem:unauthenticated` | entry point |
| Token without `customer_id` or not a UUID | `GET /transactions` | `403` `urn:txagg:problem:forbidden` | access-denied handler |
| Version | none / `1` / `2` / `abc` | 200 / 200 same body / 400 `unsupported-api-version` ×2 | detail excludes `2`, `abc` |
| Bad parameters | `limit=0`, `201`, `x`; `cursor=%%%`, `cursor=<valid base64 of junk>` | `400` `invalid-parameter` | detail excludes the value |
| Unknown path | `GET /nope` with token | `404` `not-found` problem | N/A |

**Decisions (human, 2026-11-17):**
- Work happens on branch `story/1-7-a-customer-lists-their-own-transactions-with-a-token`, cut from `main`; at the end it is pushed, the Actions run watched with `gh`, and a PR to `main` opened (as Story 1.6).
- The spec stays whole at about 3,300 tokens, above the 1,600 guideline.

</frozen-after-approval>

## Code Map

- `query-api/pom.xml` -- add `spring-boot-starter-security-oauth2-resource-server` (Boot 4 name; confirm), `org.springdoc:springdoc-openapi-starter-webmvc-ui` (version `springdoc.version` 3.2.0 in root `pom.xml` `dependencyManagement`).
- `query-api/src/main/resources/application.yaml` -- add `spring.security.oauth2.resourceserver.jwt.*`, `spring.mvc.apiversion.*`, `spring.mvc.problemdetails.enabled: true`, springdoc paths; Actuator config unchanged.
- `query-api/.../config/ActuatorExposureFilter.java` -- runs before security (`HIGHEST_PRECEDENCE`); swap `sendError(404)` for a written `not-found` problem body.
- `query-api/.../config/ClockConfig.java`, `ReadModelProperties.java` -- `Clock` and validated `businessZone` to reuse for `transactedAt` offset.
- `query-api/.../domain/ReadTransaction.java` -- field set and invariants; the list reads rows into a rest-facing view, not through `ApplyTransition` (read path).
- `query-api/src/test/.../ArchitectureRules.java:65` -- `adapter.in.rest` → `adapter.out.persistence` is the only inbound→outbound edge allowed; fixture `archfixture/adapter/in/rest/RestReadsQueryClass.java` shows the shape.
- `query-api/src/test/.../QueryDatabase.java`, `PlatformIT.java`, `ProjectionIT.java`, `LateTopicIT.java`, `ReadModelStoreIT.java`, `ReadModelMigrationIT.java` -- every context-starting IT now needs `txagg.auth.*`; `PlatformIT` probes stay tokenless and must stay green; `ReadModelMigrationIT` must accept the V2 index.
- `query-api/src/test/.../ComposeFile.java` -- read images (add `keycloak`) and paths from `compose.yaml`.
- `contracts/src/main/resources/fixtures/demo-customers.json` -- the three customer ids the realm users must carry.
- `compose.yaml:117` keycloak (`start-dev` → `start-dev --import-realm`, mount `./infra/keycloak` read-only at `/opt/keycloak/data/import`, demo password env, remove "No realm yet" comment); `:230` query-api env. `.env.example` new variables.
- `.github/workflows/ci.yml:76-80` -- integration step excludes `*ApiIT`; "API tests" step runs them.
- `pom.xml:108` failsafe -- includes `**/*IT.java`; `-Dit.test` with `!` exclusion plus `-Dsurefire.failIfNoSpecifiedTests=false` selects/excludes API tests.

## Tasks & Acceptance

**Execution:**
- [x] `infra/keycloak/txagg-realm.json` -- realm `txagg`; public client `txagg-cli` (direct access grants, standard flow off) with `oidc-audience-mapper` (`txagg-api`, access token) and `oidc-usermodel-attribute-mapper` (`customer_id`); user-profile component `unmanagedAttributePolicy: ENABLED`; three users from the fixture with `customer_id`, email, names, password from env -- AC 1
- [x] `compose.yaml`, `.env.example` -- realm import, `KEYCLOAK_DEMO_PASSWORD`, `TXAGG_AUTH_JWK_SET_URI`, `TXAGG_AUTH_ISSUER_URI` -- AC 1-2
- [x] `pom.xml`, `query-api/pom.xml`, `application.yaml` -- deps and properties per Always -- AC 2, 7
- [x] `query-api/.../config/SecurityConfig.java` -- stateless filter chain, permit list, `customer_id` authorisation, entry point + denied handler on both `exceptionHandling` and `oauth2ResourceServer` -- AC 6
- [x] `query-api/.../adapter/in/rest/{Problems,ProblemCode,ApiExceptionHandler}.java` -- code enum (code, status, title, detail), body writer for filters, `@RestControllerAdvice` extending `ResponseEntityExceptionHandler` mapping every exception to a code -- AC 6-10
- [x] `docs/problem-types.md` -- one row per `ProblemCode` -- AC 10
- [x] `query-api/src/main/resources/db/migration/V2__transaction_list_index.sql` -- the index only -- AC 12
- [x] `query-api/.../adapter/out/persistence/TransactionListQuery.java` -- keyset query, returns rows + whether more exist -- AC 3-4
- [x] `query-api/.../adapter/in/rest/{TransactionsController,TransactionPage,TransactionView,PageCursor,CurrentCustomer}.java` -- endpoint, cursor encode/decode (malformed → `invalid-parameter`), view mapping (amount string, zone offset, nulls) -- AC 3-5, 8-9
- [x] `query-api/.../config/OpenApiConfig.java` -- bearer `SecurityScheme` as global requirement, fixed server `http://localhost:8080`, title/version -- AC 11, 13
- [x] `docs/openapi/query-api.json` -- generated, pretty-printed, committed -- AC 13
- [x] unit tests: `PageCursorTest` (round trip incl. microseconds, junk), `TransactionViewTest` (amount string, offset at 23:30Z, nulls), `ProblemTypesDocTest` (enum ↔ doc), `RealmFileTest` (realm users' `customer_id` = fixture ids; mappers, component, client present; no literal password) -- AC 1, 5, 10
- [x] `query-api/src/test/.../TestTokens.java` + `TransactionsApiIT.java` -- in-test RSA key, JWKS served by a JDK `HttpServer`, signed tokens; matrix rows 1-8 over HTTP, `Content-Type`, Swagger UI and api-docs tokenless 200 -- AC 3-11, 14
- [x] `query-api/src/test/.../OpenApiDocumentIT.java` -- fetch `/v3/api-docs`, compare JSON-equal to `docs/openapi/query-api.json`; on difference write the generated file to `target/` and fail naming it; assert `API-Version` header parameter and bearer scheme present -- AC 13
- [x] `query-api/src/test/.../RealmIT.java` -- Keycloak (compose image) imports the realm; password grant per user gives `aud` ∋ `txagg-api` and fixture `customer_id`; that token on a `query-api` context pointed at the container returns 200 -- AC 1-2
- [x] existing ITs, `ReadModelMigrationIT`, `ComposeFile` -- add `txagg.auth.*`, accept V2 index, keycloak image -- regressions
- [x] `.github/workflows/ci.yml` -- `-Dit.test='!*ApiIT'` on integration step, real API step `-pl query-api -Dit.test='*ApiIT'` -- AC 14

**Acceptance Criteria:**
- Given `docker compose build && ./mvnw -B verify`, when it runs, then every module passes.
- Given compose up, when a token is fetched by password grant from `localhost:8180` for a demo user and `GET localhost:8080/transactions` called with it, then 200 with that customer's rows only.

## Design Notes

- Page body: `{"items": [...], "nextCursor": "<opaque>" | null}`. `category` and `group` are nullable objects `{code, name}`, null in this story, so Epic 3 fills them without a breaking schema change.
- `amount`: `toPlainString()` of the value with trailing zeros stripped but at least 2 decimals (`150.00`, `12.3456`).
- Cursor is not bound to a customer: it only positions the query, which is always filtered by the token's customer, so a foreign cursor reveals nothing.
- Signed tokens through a real JWKS endpoint keep the production decoder (issuer string, audience, expiry) under test, which a mocked `JwtDecoder` would bypass.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `docker compose build && ./mvnw -B verify` -- expected: all modules pass
- `./mvnw -B -pl query-api -am verify -DskipUnitTests=true -Dit.test='*ApiIT' -Dfailsafe.failIfNoSpecifiedTests=false` -- expected: API tests pass
- `docker compose up --build --wait`; `curl -d grant_type=password -d client_id=txagg-cli -d username=… -d password=… localhost:8180/realms/txagg/protocol/openid-connect/token`; `curl -H "Authorization: Bearer …" localhost:8080/transactions` -- expected: 200, own rows, `PENDING`
- `./mvnw -B -Pe2e -pl e2e-tests verify` -- expected: smoke passes
- gitleaks as in Story 1.6 -- expected: no leaks

## Implementation Notes

- CI selection: `-Dit.test='!*ApiIT'` alone overrides failsafe's `**/*IT.java` include and pulls `*Test` classes into failsafe, so the integration step uses `-Dit.test='*IT,!*ApiIT'`. Failsafe ignores `surefire.failIfNoSpecifiedTests`; both steps pass `-Dfailsafe.failIfNoSpecifiedTests=false`. The API step adds `-am`: without it `query-api` cannot resolve `contracts` on a fresh runner.
- Problem codes beyond the matrix: `bad-request` (unmapped 4xx, firewall rejections), `service-unavailable`, `internal-error`. A `ProblemErrorController` replaces Boot's `/error` page and a `RequestRejectedHandler` covers the security firewall, so no Spring default body escapes. MVC problems also carry `instance` (the request path, set by Spring); `title`/`detail` stay fixed.
- `SecurityConfig` is conditional on a servlet web application, so the non-web test contexts (`ReadModelStoreIT`, `ReadModelMigrationIT`, `ProjectionIT`) still start.
- The `ZoneId` bean for `transactedAt` lives in `ReadModelConfig` (rest may not depend on `config`); `JdbcReadModelStore`'s column list and row mapper became package-private so `TransactionListQuery` reuses them (no behaviour change).
- springdoc 3.2.0 documents the `API-Version` header from `version = "1"` by itself; `OpenApiConfig` adds the bearer scheme, the fixed server and a `Problem` schema on 400/401/403/406/500.
- Test helpers: `ApiContext` (service on a random port), `TestTokens` (RSA key + JDK `HttpServer` JWKS). `LateTopicIT` now stops its liveness probe before closing the context (it raced the graceful shutdown once in a full run).
- **Review patches (iteration 0):** `customer_id` declared admin-only in the user profile (policy stays `ENABLED`); `txagg-cli` default scope `basic` only (no email/name claims); OpenAPI customizer marks every property required and makes `category`/`group` `anyOf [$ref, null]`; `TransactionsApiIT` validates a 200 page and 400/401 problems against the committed file (atlassian validator, test scope); unreachable JWKS and database outages answer 503 `service-unavailable`; `/error` without an ERROR dispatch status answers `not-found`; new `ApiExceptionHandlerTest`, `ProblemErrorControllerTest`; firewall and non-canonical `customer_id` tests. An encoded slash (`%2F`) is refused by Tomcat with its own HTML 400 before the application runs, so it cannot carry a problem body.
- **Re-verification (2026-11-17, after patches):** `docker compose build && ./mvnw -B verify`: BUILD SUCCESS on every module (query-api 161 unit, 107 IT incl. 45 `TransactionsApiIT`, 5 `RealmIT`, 2 `OpenApiDocumentIT`). Compose under project `txagg-verify`: password-grant token for `demo-spaza` from `localhost:8180` → `GET localhost:8080/transactions?limit=3` 200, 3 `PENDING` items, `nextCursor` set, `transactedAt` at `+02:00`; no token 401; Swagger UI 200. `-Pe2e` SmokeIT 6/6. gitleaks v8.30.1 with `.gitleaks.toml` on every changed file: no leaks.

## Spec Change Log

## Review Triage Log

Iteration 0 (blind, edge-case, verification-gap layers):

| # | Layer | Finding | Verdict | Evidence | Route |
|---|-------|---------|---------|----------|-------|
| 1 | blind | `unmanagedAttributePolicy: ENABLED` lets a user edit their own `customer_id` in the account console and read another customer's rows | high | Keycloak ENABLED makes unmanaged attributes user-editable; default roles grant `manage-account`; breaks AD-10. Fix keeps policy ENABLED (AC) and declares `customer_id` managed, admin-only | patch |
| 2 | blind | OpenAPI `category`/`group`: `type [object,null]` beside `$ref` to an object schema rejects the null every response carries | medium | In 3.1 sibling keywords combine with AND; `CategoryView` is `type: object` | patch |
| 3 | blind | No test validates real responses against the committed description | medium | `OpenApiDocumentIT` compares generated to committed only; would have caught #2 | patch |
| 4 | blind | Schemas mark no field required though every field is always written | low | Direct annotation change; clients cannot rely on presence | patch |
| 5 | blind+edge | Unreachable JWKS (Keycloak down or still starting) answers 500 `internal-error`, not 503 | medium | `AuthenticationServiceException` is rethrown by the bearer filter's default failure handler → container error → `ProblemErrorController` 500; query-api does not wait for Keycloak | patch |
| 6 | edge | Database unreachable answers 500 `internal-error`; `service-unavailable` is listed but never produced by MVC | medium | `ApiExceptionHandler.unexpected` maps every exception to 500 | patch |
| 7 | blind | `problem-types.md` says the cause of `internal-error` is in the logs; only the class name is | low | Direct correction of the doc wording (messages may carry request values, so they stay out) | patch |
| 8 | blind+edge+verif | Direct `GET /error` answers 500; `ProblemErrorController` untested | low | No `ERROR_STATUS_CODE` on a REQUEST dispatch → `forStatus(500)`; direct fix plus a unit test | patch |
| 9 | verif+blind | Firewall rejection → `bad-request` problem untested | medium | Pre-verified: no test sends a firewall-rejected non-Actuator path | patch |
| 10 | verif+blind | `internal-error` / `codeFor` fallbacks untested | medium | Pre-verified: nothing outside `ProblemTypesDocTest` touches them | patch |
| 11 | verif | Non-canonical `customer_id` (`1-1-1-1-1`, non-string) refusal untested | medium | Pre-verified: dropping the canonical check passes every test | patch |
| 12 | blind | Access tokens carry email and names via realm default client scopes | low | Client sets no `defaultClientScopes`, so `profile`/`email` apply; one-line data-minimisation fix | patch |
| 13 | verif+blind | Compose issuer/JWKS split and realm mount not verified automatically | medium | Frozen Never assigns the e2e token call to Story 1.8, whose AC covers it; checked by hand in this story | reject |
| 14 | blind | Filter-written problems lack `instance` | low | `instance` is optional in RFC 9457 and not required by the schema; cosmetic | reject |
| 15 | blind | 401 omits `error="invalid_token"` | low | RFC 6750 SHOULD; fix needs a branch on presented-vs-absent token; no client relies on it | reject |
| 16 | blind+edge | Empty `limit=` becomes 50 while empty `cursor=` is 400 | low | Unlikely; fix changes the parameter to a string with its own parsing | reject |
| 17 | blind | Spec text contradicts code (CI flags, "confirm") and sprint status | low | Fix is a spec edit; status sync happens at step 5 | reject |
| 18 | blind | Doc meaning and enum detail can drift; OpenAPI lacks 404/405 | false | The meaning column is not the detail text; `GET /transactions` cannot answer 404/405 | reject |
| 19 | edge | Cursor instant beyond PostgreSQL range → 500 | low | Only a hand-crafted cursor reaches it; fix adds a range guard | reject |
| 20 | edge | Non-canonical cursor (nanos, offset form) accepted | low | Only hand-crafted; positions the caller's own list; fix adds a guard | reject |
| 21 | edge | Logging key `exception` is outside the log-field allowlist | false | The allowlist (AD-14) bars personal data; an exception class name is none | reject |
