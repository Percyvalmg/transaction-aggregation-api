---
id: SPIKE-02
title: Open questions left by the architecture spine
type: technical-spike
status: complete
date: 2026-11-16
informs: ARCHITECTURE-SPINE.md
follows: SPIKE-01-stack-validation.md
---

# SPIKE-02 — Open questions

## Why

The architecture spine listed questions that SPIKE-01 had not covered, each with a fallback. This spike ran them so the first platform story starts from facts. Its code was throwaway and is not in the repository.

## Method

The SPIKE-01 application was extended and run as one Spring Boot test suite of 13 tests against four containers started by Testcontainers 2.0.5.

| Component | Version |
|---|---|
| JDK | Temurin 25.0.2 |
| Spring Boot | 4.1.2 (Spring Security 7.1.2, Flyway 12.4.0, Micrometer Tracing 1.7.2, OpenTelemetry API 1.62.0) |
| PostgreSQL image | `postgres:18.7` |
| Kafka image | `apache/kafka:4.2.2` |
| Registry image | `quay.io/apicurio/apicurio-registry:3.3.4` |
| Keycloak image | `quay.io/keycloak/keycloak:26.8.2` |
| springdoc-openapi | 3.2.0 |
| Resilience4j | 2.4.0 |

## Results

Thirteen of thirteen tests passed.

| # | Question from the spine | Result |
|---|---|---|
| 1 | Do PostgreSQL 18.7 and Kafka 4.2.2 behave as the spiked pair did? | Yes. All five SPIKE-01 pipeline tests passed unchanged: idempotent ingest, Avro round trip, duplicate delivery applied once, four concurrent relays publishing 300 rows once each, broker paused then recovered. |
| 2 | Is a token issued outside accepted while keys are fetched inside? | Yes. Keycloak's hostname was fixed to an address the application cannot reach. With both `jwk-set-uri` and `issuer-uri` set, the application fetched keys from the reachable address, checked the issuer as a string, and never called it. |
| 3 | Do the audience and `customer_id` claim arrive from an imported realm? | Yes. The token carried `aud: txagg-api` and `customer_id` as a UUID string, from an audience mapper and a user-attribute mapper on the client. |
| 4 | Does the trace survive the outbox hop? | Yes. The trace id recorded at ingest equalled the trace id seen in the Kafka listener, with the relay running outside the ingest span. |
| 5 | Does the registry reject an incompatible schema? | Yes. With the global rule set, a compatible version was accepted and an incompatible one refused with HTTP 400, `RuleViolationException`. |
| 6 | Where does the serializer put the schema id? | In the payload. Records had no headers; the value starts with a zero byte and a four-byte id. |
| 7 | Do Flyway migrations run per schema under restricted roles? | Yes. Each role migrated its own schema, with its own history table. Neither role could read the other's schema or create tables in `public`. |
| 8 | Do the bulkhead and retry annotations work? | Yes. `@Bulkhead` rejected a second concurrent call and `@Retry` succeeded on the third attempt, alongside `@CircuitBreaker`. |
| 9 | Does header versioning behave as intended? | Yes. No header resolved to version 1, `API-Version: 2` reached the version 2 handler, and `API-Version: 9` returned 400. |
| 10 | Are errors RFC 9457 bodies? | Partly. The unsupported-version 400 and a 404 came back as `application/problem+json`. A request with no token returned 401 with an empty body and a `WWW-Authenticate` header. |
| 11 | Does springdoc render header-versioned endpoints? | Partly. It documents the `API-Version` header with the supported values, but merges two versions of one path into a single operation. |

## Configuration that worked

Resource server, in both public services:

```properties
spring.security.oauth2.resourceserver.jwt.jwk-set-uri=<in-network Keycloak>/realms/txagg/protocol/openid-connect/certs
spring.security.oauth2.resourceserver.jwt.issuer-uri=<issuer as clients see it>/realms/txagg
spring.security.oauth2.resourceserver.jwt.audiences=txagg-api
```

Keycloak, started with `start-dev --import-realm`, the realm file under `/opt/keycloak/data/import`, and `KC_HOSTNAME` set to the address clients use. The realm file needs:

- a client with an `oidc-audience-mapper` (`included.custom.audience=txagg-api`) and an `oidc-usermodel-attribute-mapper` (`user.attribute=customer_id`, `claim.name=customer_id`);
- users with `email`, `firstName`, `lastName` and a `customer_id` attribute;
- a user-profile component with `unmanagedAttributePolicy` set to `ENABLED`, so the `customer_id` attribute is kept.

Registry: environment variable `APICURIO_RULES_GLOBAL_COMPATIBILITY=BACKWARD` on the container. `GET /apis/registry/v3/admin/rules` then lists `COMPATIBILITY`.

API versioning:

```properties
spring.mvc.apiversion.use.header=API-Version
spring.mvc.apiversion.default=1
spring.mvc.apiversion.supported=1,2
spring.mvc.problemdetails.enabled=true
```

Handlers declare their version with `@GetMapping(value = "/path", version = "1")`.

Database roles and schemas, created by the init script as superuser. Each service connects as its role with `currentSchema=<schema>` in the JDBC URL and sets `spring.flyway.schemas` and `spring.flyway.default-schema` to its schema.

```sql
create role ingestion login password '...';
create schema ingestion authorization ingestion;
```

Tracing: the ingest transaction writes `00-<traceId>-<spanId>-01` to a `traceparent` column on the outbox row. The relay adds it to the record as a `traceparent` header. The listener continues the trace when `spring.kafka.listener.observation-enabled=true`.

Dependencies beyond the Spring Boot starters: `org.flywaydb:flyway-database-postgresql` and `spring-boot-starter-aspectj`.

## Surprises

- A 401 from Spring Security has no body. RFC 9457 bodies for authentication and authorisation failures need an entry point and an access-denied handler in each public service.
- The registry refuses an incompatible schema with HTTP 400, not 409.
- springdoc shows one operation per path and method, so two live versions of one endpoint cannot both be described. This does not matter while each endpoint has one version.
- Resilience4j annotations work through a proxy. A field read through the proxied bean is null; state must be read through a method.
- Spring wraps a PostgreSQL "permission denied" error; the text is in the cause, not the top-level message.

## Not covered

- `docker compose up` itself: the PostgreSQL 18 volume path, container networking and start-up order. Everything here ran under Testcontainers with the application on the host.
- The realm import without the user-profile component, so it is not known whether that component is strictly required.
- A 403 response, and the entry point that would give 401 a problem body.
- OTLP export to a backend, and how the relay's own span links to the ingest trace.
- A Kafka health indicator for readiness.
- ArchUnit reading Java 25 classes.
- The adapter contract test running against the packaged `mock-sources` image.

## Effect on the spine

| Spine item | Outcome |
|---|---|
| Open question: pinned PostgreSQL and Kafka pair | Closed. Pins stay. |
| Open question: token across the compose boundary | Closed for the mechanism; AD-10 now names the two properties. Compose networking is still to be run. |
| Open question: trace through the outbox | Closed; AD-14 now names the `traceparent` column and header. |
| Open question: registry compatibility and schema id | Closed; AD-5 and AD-15 updated. |
| Open question: Flyway under restricted roles | Closed; AD-2 now says each role owns its schema. |
| Open question: bulkhead and retry annotations | Closed. |
| Open question: RFC 9457 for security errors | Answered: not by default. The API convention now requires the handlers. |
| Open question: springdoc and header versioning | Answered: one operation per path. The API convention now allows one live version per endpoint in this build. |
