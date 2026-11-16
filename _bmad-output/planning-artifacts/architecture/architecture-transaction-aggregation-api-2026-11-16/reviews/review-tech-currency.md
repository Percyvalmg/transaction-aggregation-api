---
review: tech-currency
target: ../ARCHITECTURE-SPINE.md
date: 2026-11-16
verdict: pass-with-findings
---

# Review — technology currency and reality check

## Verdict

Every pinned artifact and image exists at the pinned version, and no hard incompatibility was found between the pins. Nothing in the Stack table was asserted from stale data. Roughly half the stack was run in SPIKE-01; the other half (PostgreSQL 18, Kafka broker 4.2.2, Flyway, Keycloak, springdoc, ArchUnit, OpenTelemetry, Spring API versioning, RFC 9457, Apicurio compatibility rule) is confirmed by metadata or docs only and has never been run on this stack. Six of those carry a concrete gotcha listed under Findings.

## Method

All lookups made on 2026-11-16.

- Maven artifacts: `maven-metadata.xml` and POMs fetched directly from `repo1.maven.org`. `search.maven.org` not used.
- Boot-managed versions: read from `spring-boot-dependencies-4.1.2.pom`.
- Images: Docker Hub tag API (`hub.docker.com/v2/repositories/.../tags/<tag>`) and quay.io tag API.
- Behavioural claims: jars downloaded and inspected (`javap`, `spring-configuration-metadata.json`), plus official docs.
- Nothing was executed. "Inspected" below means bytecode or metadata was read, not run.

Evidence levels used in the table:

- **spike**: ran for real in SPIKE-01.
- **metadata**: artifact or tag exists at that version in the authoritative registry.
- **inspected**: jar contents or Boot BOM read by this review.
- **docs**: official documentation.
- **unconfirmed**: none of the above settles it.

## Table

| Technology | Pinned | Exists / current? | Evidence | Risk |
| --- | --- | --- | --- | --- |
| Java (Temurin) | 25 | Yes. Current build is 25.0.5+8 (2026-10-22). Docker `eclipse-temurin:25-jdk` and `25-jre` exist. | spike (on 25.0.2); metadata (Adoptium API, Docker Hub) | Low. Spike ran three patch levels back. |
| Spring Boot | 4.1.2 | Yes, released 2026-10-22, latest 4.1 patch. 4.2.0 is at RC2 (2026-11-05), so GA is close. | spike; metadata | Low. Expect 4.2.0 GA during the build; stay on 4.1.x. |
| Spring Framework | 7.0.10 (via Boot) | Yes. Boot 4.1.2 BOM manages 7.0.10. | spike; inspected (BOM) | Low. |
| Maven | 3.9.9 (wrapper) | Exists but stale. Latest 3.9 line is 3.9.16 (2026-05-13). Maven 4 is still `4.0.0-rc-7`. Docker `maven:3.9.9-eclipse-temurin-25` does not exist; `maven:3.9.16-eclipse-temurin-25` does. | metadata. Spike does not record its Maven version. | Low. See F6. |
| Spring for Apache Kafka | 4.1.2 (Boot-managed) | Yes. BOM confirms 4.1.2, latest 4.1 patch. | spike; inspected (BOM) | Low. |
| Kafka clients | 4.2.2 (Boot-managed) | Yes (2026-09-22). BOM confirms 4.2.2. Upstream latest is 4.4.0. | spike; inspected (BOM) | Low. Two minors behind upstream by Boot's choice. |
| `apache/kafka` image, KRaft | 4.2.2 | Yes on Docker Hub (2026-09-28). Latest is 4.4.0. | metadata. Spike ran 4.1.0. | Low. See "Spike gap". |
| PostgreSQL image | 18.7 | Yes: `postgres:18.7` and `18.7-alpine`, pushed 2026-11-15 (one day old). Latest 18 minor. | metadata. Spike ran `17-alpine`. | Medium. See F1 and "Spike gap". |
| PostgreSQL JDBC driver | 42.7.14 (Boot-managed) | Yes, latest. | spike (against PG 17); inspected (BOM) | Low. |
| Flyway | Boot-managed = 12.4.0 | Yes. Upstream latest is 13.12.2 (a major ahead). | inspected (BOM, jar). Not in the spike at all. | Medium. See F2. |
| Flyway vs PostgreSQL 18 | 12.4.0 vs 18.7 | Compatible. `flyway-database-postgresql` 12.4.0 names `18` as its latest tested major, so no upgrade warning and no failure. | inspected (`PostgreSQLDatabase` constant pool) | Low for compatibility. Never run. |
| Apache Avro | 1.12.2 | Yes, latest (2026-08-17). `avro-maven-plugin` 1.12.2 exists. | spike; metadata | Low. |
| Avro `SERIALIZABLE_PACKAGES` | n/a | Required. | spike (the `SecurityException` was hit and fixed) | Low once set in every JVM, including Surefire and Failsafe forks. |
| Apicurio Registry image | 3.3.4 | Yes on quay.io (2026-11-03) and Docker Hub. Latest. | spike; metadata | Low. |
| Apicurio Avro serde | 3.3.4 | Yes, latest (2026-11-03). | spike; metadata | Low. |
| Apicurio artifact naming `<topic>-value` | n/a | Correct. Default strategy is `TopicIdStrategy`. | spike (registered `txn.ingested-value`); docs | Low. |
| Apicurio `BACKWARD` compatibility | n/a | Not a default. "If no global rules are configured, then no rules are applied." Must be set with `apicurio.rules.global.compatibility=BACKWARD` or a rule through the REST API. | docs. Spike lists schema evolution as not covered. | Medium. See F3. |
| Resilience4j `resilience4j-spring-boot4` | 2.4.0 | Yes, the only release of that artifact (2026-03-14). Built against Boot 4.0.0 and Framework 7.0.2. | spike (on Boot 4.1.2); metadata | Low for circuit breaker. See F4 for time limiter. |
| `spring-boot-starter-aspectj` | 4.1.2 | Yes. | spike; metadata | Low. |
| Resilience4j `@Bulkhead`, `@TimeLimiter`, `@Retry` annotations | 2.4.0 | Exist. | unconfirmed. Spike ran `@CircuitBreaker` by annotation; bulkhead by programmatic decorator; timeout by HTTP client read timeout. | Medium. See F4. |
| Keycloak image | 26.8.2 | Yes on quay.io (`quay.io/keycloak/keycloak:26.8.2`, 2026-11-12). Latest; `latest` and `26.8` point at the same build. | metadata | Low for existence. |
| Keycloak realm import in compose | n/a | Supported: `start-dev --import-realm` with files in `/opt/keycloak/data/import`. Import is skipped when the realm already exists. | docs (keycloak.org/server/containers, /server/importExport) | Medium. Never run. See F5. |
| OAuth2 resource server starter | Boot-managed | `spring-boot-starter-security-oauth2-resource-server` 4.1.2 exists. Properties `issuer-uri`, `jwk-set-uri`, `audiences` exist. Spring Security 7.1.2. | metadata; inspected | Low. |
| springdoc-openapi | 3.2.0 | Yes, latest (2026-10-24). Its parent POM is `spring-boot-starter-parent` 4.1.2. Docs matrix: Boot 4.1.x pairs with springdoc 3.1.x to 3.2.x. | metadata; inspected; docs (springdoc.org FAQ) | Low for Boot 4.1 compatibility. |
| springdoc and Spring 7 API versioning | 3.2.0 | Aware of it. Jar contains `org.springdoc.core.versions.HeaderVersionStrategy` and `org.springdoc.webmvc.api.SpringDocApiVersionStrategy`. Support began in 3.0.0. How a header version appears in the generated document is not described in the docs. | inspected; unconfirmed for rendered output | Low to medium. Cosmetic if wrong, but it is reviewer-facing. |
| Spring Framework 7 API versioning, `API-Version` header | Framework 7.0.10 | Feature exists. Boot 4.1.2 properties are `spring.mvc.apiversion.use.header`, `spring.mvc.apiversion.default`, `spring.mvc.apiversion.supported`, `spring.mvc.apiversion.detect-supported`, `spring.mvc.apiversion.required`. | inspected (`spring-boot-webmvc-4.1.2` metadata). Not in the spike. | Medium. See F7: the memlog names a prefix that does not exist. |
| RFC 9457 problem details | Framework 7 | Supported. `spring.mvc.problemdetails.enabled` exists and defaults to `false`. | inspected | Low. Must be switched on; Spring Security's 401 and 403 responses are not covered by that switch. |
| ArchUnit | 1.5.1 | Yes, latest (2026-09-25). | metadata | Low. |
| ArchUnit vs Java 25 class files | 1.5.1 | Compatible. Its shaded ASM defines class-file versions through `V27`. | inspected (`Opcodes` constants) | Low. Never run. |
| Testcontainers | 2.0.5 | Yes, latest (2026-04-20). Boot 4.1.2 also manages 2.0.5, so the pin is redundant. | spike; inspected (BOM) | Low. |
| Testcontainers 2 module names | 2.0.5 | `testcontainers-postgresql`, `testcontainers-kafka`, `testcontainers-junit-jupiter` exist. Classes `org.testcontainers.postgresql.PostgreSQLContainer` and `org.testcontainers.kafka.KafkaContainer` exist; the latter accepts `apache/kafka`. | spike; inspected | Low. |
| Testcontainers Keycloak | not named | No official module (`org.testcontainers:testcontainers-keycloak` is absent). Third-party `com.github.dasniko:testcontainers-keycloak` 4.4.0 exists. | metadata | Low. The spine does not say whether integration tests start Keycloak. |
| `spring-boot-starter-opentelemetry` | Boot-managed | Yes at 4.1.2. Brings `micrometer-tracing-bridge-otel`, `micrometer-registry-otlp`, `opentelemetry-exporter-otlp`. OpenTelemetry 1.62.0, Micrometer Tracing 1.7.2. | metadata; inspected. Not in the spike. | Medium for AD-14. See "Could not confirm". |
| Kafka trace propagation | Boot-managed | `spring.kafka.template.observation-enabled` and `spring.kafka.listener.observation-enabled` exist; both are off by default. | inspected | Medium. Trace through the outbox is listed by the spike as not covered. |
| Structured JSON logs | Boot built-in | `logging.structured.format.console` exists. | inspected | Low. |
| Actuator readiness reflecting Kafka (AD-14) | Boot 4.1.2 | `spring-boot-kafka` 4.1.2 contains no health indicator. | inspected | Low. A custom indicator has to be written; note it in the story. |
| `spring-boot-starter-kafka`, `spring-boot-starter-flyway` | 4.1.2 | Both exist. | metadata | Low. |

## Spike gap: PostgreSQL 17 vs 18.7, Kafka image 4.1.0 vs 4.2.2

**Kafka: not a material risk.** The spike ran clients 4.2.2 against a 4.1.0 broker. The spine pins broker 4.2.2, which matches the clients exactly, a safer pairing than the one that passed. Both are KRaft-only 4.x. Testcontainers' `KafkaContainer` configures the image through environment variables and is not tied to a broker version. What remains is that the exact tag has never been started here.

**PostgreSQL: a small real risk, and not in the SQL.** The statements the spike proved (`ON CONFLICT DO NOTHING`, `FOR UPDATE SKIP LOCKED`, version-guarded upsert) are unchanged in 18, the driver is current, and the managed Flyway supports 18. The risk is the image: from 18 the official image moved its data directory and declared volume (see F1). Testcontainers mounts no volume, so integration tests would pass while `docker compose up` misbehaves. Also, `18.7` was pushed one day before this review.

Both gaps close with one run of the first integration test and one `docker compose up` on the pinned tags. Do that in the scaffold story before anything else depends on it.

## Findings

### F1 — PostgreSQL 18 image changed its data path (medium)

From 18, the official image sets `PGDATA` to `/var/lib/postgresql/18/docker` and declares the volume at `/var/lib/postgresql`. A compose volume mounted at the pre-18 path `/var/lib/postgresql/data` fails or leaves data outside the volume. Source: docker-library/postgres PR 1259 and issue 1370.

**Fix:** mount the compose volume at `/var/lib/postgresql`, and pick one tag flavour (`18.7` or `18.7-alpine`) for both compose and Testcontainers, since the spine says "18.7" and the spike used alpine.

### F2 — Flyway was never run, and the starter does not bring the PostgreSQL module (medium)

`spring-boot-starter-flyway` 4.1.2 pulls `spring-boot-flyway`, which depends on `flyway-core` only. `flyway-database-postgresql` is managed by the BOM at 12.4.0 but not included. Without it Flyway fails at startup with an unsupported-database error. AD-2 also needs one history table per service schema, under a role limited to that schema, which has not been tried.

**Fix:** add `org.flywaydb:flyway-database-postgresql` (no version) to each service, and prove one migration per schema and role against `postgres:18.7` in the scaffold story.

### F3 — `BACKWARD` compatibility is not on by default in Apicurio (medium)

AD-5 says schemas are "registered as `<topic>-value` with `BACKWARD` compatibility". Apicurio applies no rule unless one is configured, and the spike did not cover compatibility. As written, a builder using auto-register gets no compatibility check at all.

**Fix:** set `APICURIO_RULES_GLOBAL_COMPATIBILITY=BACKWARD` on the registry container in compose and in Testcontainers, state that in AD-5, and add a test that an incompatible schema is rejected.

### F4 — The per-source time limiter is unproven and constrains the port signature (medium)

AD-12 gives each adapter a named Resilience4j "circuit breaker, bulkhead and time limiter" by annotation. The spike proved `@CircuitBreaker` by annotation, the bulkhead only through programmatic decorators, and the timeout only as an HTTP client read timeout. Resilience4j's `@TimeLimiter` works only on methods returning `CompletionStage` or a reactive type, which would force an asynchronous `TransactionSource` port.

**Fix:** either reword AD-12 to "circuit breaker, bulkhead, and HTTP client connect and read timeouts" (what the spike ran), or keep the time limiter and state that the adapter method returns `CompletionStage`; verify `@Bulkhead` and `@Retry` by annotation in the first adapter story.

### F5 — Keycloak issuer in compose is unverified (medium)

Image and import mechanism are confirmed by docs, but nothing was run. Two things commonly break: the token's `iss` is built from the hostname the client used (`localhost:<port>`), while services inside compose reach Keycloak as `keycloak:8080`, so issuer validation fails; and the `customer_id` claim and audience both need protocol mappers in the realm JSON. Import is also skipped when the realm already exists, so edits to the realm file need a fresh container.

**Fix:** fix the issuer with Keycloak's hostname setting (or set `issuer-uri` and `jwk-set-uri` separately), put the two mappers in the realm export, and prove a token from the host is accepted by a service in compose during the security story.

### F6 — Maven 3.9.9 is seven patches behind (low)

3.9.16 is current. The `maven:3.9.9-eclipse-temurin-25` image does not exist, which matters if the Dockerfile builder stage uses a Maven image.

**Fix:** pin the wrapper to 3.9.16, and build in the Dockerfile with `./mvnw` on `eclipse-temurin:25-jdk` or with `maven:3.9.16-eclipse-temurin-25`.

### F7 — Memlog names a property prefix that does not exist (low)

The memlog decision on API versioning says "strategy set once via `spring.mvc.api-versioning` config". Boot 4.1.2 has no such prefix. The real keys are `spring.mvc.apiversion.use.header=API-Version` and `spring.mvc.apiversion.default=1`. The spine itself does not name the prefix, so it is not wrong, but stories derived from the memlog would be. Web sources disagree on this name, which is the likely origin.

**Fix:** correct the memlog entry and add the two property keys to the API row of the conventions table.

## Could not confirm

Nothing below is contradicted; each is simply not run and not settled by metadata.

1. `postgres:18.7` and `apache/kafka:4.2.2` actually starting under Testcontainers 2.0.5 and compose.
2. Flyway 12.4.0 migrating three schemas under three restricted roles on PostgreSQL 18.7.
3. Apicurio rejecting an incompatible schema once the `BACKWARD` rule is set.
4. `@Bulkhead`, `@TimeLimiter` and `@Retry` by annotation on Boot 4.1.2.
5. Keycloak 26.8.2 realm import with a `customer_id` mapper, audience mapper, and an issuer that validates both from the host and inside compose.
6. Spring Framework 7 API versioning end to end: header absent resolving to `1`, and the response for an unsupported version.
7. How springdoc 3.2.0 renders a header-versioned API in the generated OpenAPI document.
8. ArchUnit 1.5.1 importing real Java 25 class files (bytecode support is present; not run).
9. OpenTelemetry: trace context stored on the outbox row and restored as Kafka headers by the relay (AD-14). This needs manual propagation code and is the least-proven rule in the spine.
10. RFC 9457 bodies for Spring Security 401 and 403 and for API-version errors.
11. The Maven version the spike used.

## Sources

- `https://repo1.maven.org/maven2/` — `maven-metadata.xml` for every artifact in the table; `org/springframework/boot/spring-boot-dependencies/4.1.2/spring-boot-dependencies-4.1.2.pom`
- `https://hub.docker.com/v2/repositories/{apache/kafka,library/postgres,library/eclipse-temurin,library/maven}/tags/`
- `https://quay.io/api/v1/repository/{keycloak/keycloak,apicurio/apicurio-registry}/tag/`
- `https://api.adoptium.net/v3/assets/latest/25/hotspot`
- `https://springdoc.org/` (FAQ compatibility matrix)
- `https://www.apicur.io/registry/docs/apicurio-registry/3.3.x/getting-started/assembly-intro-to-registry-rules.html`
- `https://www.apicur.io/registry/docs/apicurio-registry/3.3.x/getting-started/assembly-configuring-kafka-client-serdes.html`
- `https://www.keycloak.org/server/containers`, `https://www.keycloak.org/server/importExport`
- `https://github.com/docker-library/postgres/pull/1259`, `https://github.com/docker-library/postgres/issues/1370`
