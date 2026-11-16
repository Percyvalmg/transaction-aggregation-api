---
title: 'Story 1.1: System starts with one command'
type: 'feature'
created: '2026-11-16'
status: 'done'
route: 'dispatch'
review_loop_iteration: 0
baseline_commit: 'e558339859f50258bf31165b53080571cd268a81'
context:
  - '{project-root}/_bmad-output/implementation-artifacts/epic-1-context.md'
  - '{project-root}/_bmad-output/planning-artifacts/epics.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The repository holds only planning documents. A reviewer cannot build or start anything, and later stories have no reactor, containers, health checks, layering rules or CI to build on.

**Approach:** Build the `platform` unit (AD-15): one Maven reactor of six modules with empty but runnable Spring Boot applications, one root `Dockerfile`, a `compose.yaml` that starts all nine containers healthy, the PostgreSQL init script, per-service health, JSON logs, OTLP export, ArchUnit rules, and a GitHub Actions workflow in the spine's build order. No business behaviour.

## Boundaries & Constraints

**Always:**
- Story 1.1 of `epics.md` (lines 354-418) is the acceptance source; every criterion there applies.
- Versions are exactly those of the spine's Stack table. Base package `com.percyvalmasuku.txagg.<ingestion|categoriser|query|mocks|contracts>`.
- A service module depends on `contracts` only. Services share no code, so the Kafka health indicator, `Clock` bean and ArchUnit test are repeated in each service.
- All configuration is environment variables bound to `txagg.*` or Spring properties, every one documented in `.env.example`.
- The init script under `infra/postgres` is the only definition of roles and schemas; compose and every integration test use that file.
- Integration tests use the compose image tags.

**Never:**
- No tables, migrations with content, Avro schemas, topics, endpoints beyond Actuator, security configuration, realm file, or demo data: those belong to Stories 1.2 to 1.7.
- No JPA. No shared library module besides `contracts`.
- No real credential, key or token in any committed file.
- No password default in `compose.yaml`, the init script or any `application.yaml`.
- No push to `main`, and no force push.

**Decisions (human, 2026-11-16):**
- Passwords come only from `.env`. The start is `cp .env.example .env && docker compose up`; `.env.example` holds throwaway local values, labelled as such. Compose fails with a clear message when a password variable is unset (`${VAR:?message}`). This narrows the story's "one command" criterion to one copy plus one command.
- Work happens on branch `story/1-1-system-starts-with-one-command`. The agent pushes that branch to `origin` at the end and watches the Actions run with `gh` to prove the CI criterion.
- The spec stays whole at about 2,400 tokens, above the 1,600 guideline.

</frozen-after-approval>

## Code Map

Greenfield: the repository has only `docs/`, `_bmad/`, `_bmad-output/`, `.gitignore` (already ignores `target/`, `.env`, `.env.*`, keeps `.env.example`). Nothing to reuse; do not edit `docs/` or planning artifacts.

- `_bmad-output/planning-artifacts/architecture/architecture-transaction-aggregation-api-2026-11-16/ARCHITECTURE-SPINE.md` -- layer diagram (lines 24-53), Stack (208-228), source tree (302-320)
- `.../SPIKE-02-open-questions.md` -- proven: role and schema SQL, `currentSchema` plus `spring.flyway.schemas` and `default-schema`, registry rule variable and `GET /apis/registry/v3/admin/rules`
- `.../SPIKE-01-stack-validation.md` -- Testcontainers 2 names; read versions from `repo1.maven.org`, not `search.maven.org`
- Local tools: Temurin 25 at `/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home` (default `java` is 21, so set `JAVA_HOME`); no `mvn`, `actionlint` or `gitleaks` installed; Docker 29.5 with 8 GB, Compose v5.1.

## Tasks & Acceptance

**Execution:**
- [x] `pom.xml`, `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties` -- reactor on the Boot 4.1.2 parent, Java 25, the six modules, managed versions for ArchUnit and Testcontainers, surefire for `*Test`, failsafe for `*IT`, profile `e2e` -- one build definition
- [x] `contracts/pom.xml`, `e2e-tests/pom.xml` -- `contracts` as an empty jar module; `e2e-tests` runs only under `-Pe2e`, with one smoke test that reads liveness and readiness of `query-api` and `ingestion-service` on their host ports -- gives the end-to-end stage something real to run
- [x] `ingestion-service/`, `categoriser-service/`, `query-api/` -- Boot application; packages `domain`, `application`, `adapter.in`, `adapter.out`, `config`; `Clock` bean and Kafka health indicator (admin client `describeCluster` with a short timeout) in `config`; `application.yaml` with own-role datasource, Flyway on own schema, readiness group of database and Kafka, liveness and readiness as the only HTTP Actuator endpoints, structured JSON console logs, OTLP traces and metrics -- runnable skeleton
- [x] `mock-sources/` -- Boot application under `mocks` with health, JSON logs and OTLP only; no database or Kafka -- the fourth deployable
- [x] each service `src/test/.../ArchitectureTest.java` -- ArchUnit: spine dependency diagram; no Spring Web, Spring Kafka, JDBC, JPA or Resilience4j in `domain` and `application`; no `float` or `double` there; no clock read without a `Clock` outside `config`. Add violating fixture classes in test scope and assert each rule fails on them -- empty packages would otherwise pass anything; also proves ArchUnit reads Java 25 classes
- [x] each service `src/test/.../PlatformIT.java` -- Testcontainers PostgreSQL 18.7 with the init script and Kafka 4.2.2: Flyway history table lies in the own schema; the role cannot create in `public` or read another schema; readiness goes down and liveness stays up when Kafka stops -- executable proof of the schema and health criteria
- [x] `infra/postgres/01-roles-and-schemas.sh` -- create the three login roles from environment passwords, a schema owned by each, revoke `public` privileges -- AD-2
- [x] `Dockerfile`, `.dockerignore` -- one build stage compiling the reactor once with a BuildKit cache mount on the Maven repository; one runtime stage (Temurin 25 JRE, non-root) copying the jar chosen by `MODULE` -- no four-fold compile
- [x] `compose.yaml`, `.env.example` -- nine services at the pinned tags; PostgreSQL volume at `/var/lib/postgresql`; Kafka KRaft, one broker, auto-creation off; registry with the global `BACKWARD` rule; Keycloak `start-dev`, no realm; every password as `${VAR:?}` with no default; health checks on all, `depends_on` with `service_healthy`; memory limit and `MaxRAMPercentage` per JVM container; `demo` profile active; host ports from variables -- one-command start
- [x] `.github/workflows/ci.yml`, `.gitleaks.toml` -- gitleaks job with an allowlist path reserved for `infra/keycloak/`; build job: `cp .env.example .env`, package and unit tests, `docker compose build`, `verify` for integration tests, `docker compose up --wait`, `-Pe2e verify`, tear down -- spine build order
- [x] `README.md` -- stub: prerequisite (Docker), `cp .env.example .env && docker compose up`, host ports -- reviewer entry point

**Acceptance Criteria:**
- Given a clean clone, no JDK and `.env` copied from `.env.example`, when `docker compose up --wait` runs, then all nine containers report healthy and the reactor is compiled in one build stage.
- Given the stack is up, when Kafka is stopped, then each service's readiness is down and liveness is up, and no Actuator path other than liveness and readiness answers.
- Given the stack is up, when the registry rules and broker configuration are read, then `COMPATIBILITY` is `BACKWARD` and auto-creation is off.
- Given a class in `domain` that uses `double`, imports JDBC or calls `Instant.now()`, when the ArchUnit rules are evaluated on it, then they fail.
- Given no `.env`, when `docker compose up` runs, then it stops with a message naming the missing variable.
- Given the repository, when gitleaks scans it, then it reports nothing.
- Given the story branch is pushed, when the Actions workflow runs, then every job passes.

## Implementation Notes

- Registry health is on its management port 9000, not 8080.
- JVM flags travel in `JAVA_OPTS`; `JAVA_TOOL_OPTIONS` makes the JVM print a line that is not JSON.
- The JRE and Keycloak images have no curl or wget; their health checks use bash `/dev/tcp`.
- "Liveness and readiness only" is a servlet filter in `config` that answers 404 for every other Actuator path, decided on the decoded, parameter-stripped path (review pass 1 found the raw-URI version could be bypassed).
- Published ports bind to `127.0.0.1`. Memory limits total about 5.2 GB; `otel-lgtm` needs 1280 MB.
- Boot 4.1.2 property names, read from its configuration metadata: `management.opentelemetry.tracing.export.otlp.endpoint`, `management.otlp.metrics.export.url`, `logging.structured.format.console=ecs`.
- `-DskipUnitTests=true` skips `*Test` and keeps `*IT`; CI uses it for the integration stage.
- The floating-point rule cannot see a local `double` computed from literals; byte code holds no local variable types.
- JPA and Resilience4j are on no classpath yet, so the library rule has no failing fixture for those two.
- Kafka and the registry have no volume; recorded in `deferred-work.md` for Story 1.8.
- Verified locally on 2026-11-16: `./mvnw verify` (all modules), nine healthy containers, e2e smoke test, registry rule, broker setting, Kafka-stop readiness, gitleaks.

## Spec Change Log

## Review Triage Log

Pass 1 (2026-11-16). Layers: blind-hunter (B), edge-case-hunter (E), verification-gap (V).

| # | Layer | Finding | Verdict | Evidence | Route |
|---|---|---|---|---|---|
| 1 | B, E | Actuator filter matches the raw URI; encoded or `;` paths bypass it | high | Reproduced on the mock-sources jar: `/%61ctuator/health` and `/actuator;x=1/health` answer 200. Breaks the "only liveness and readiness" criterion. | patch |
| 2 | B | Host ports bind to all interfaces | medium | `"${PORT}:8080"` publishes on 0.0.0.0; Keycloak admin with the known throwaway password is reachable from the LAN, while `.env.example` says localhost. | patch |
| 3 | B | Kafka and registry have no volume; README says only `down -v` deletes data | low | True, but no topic, schema or row exists in this story. README sentence corrected; volumes recorded for Story 1.8, which owns restart on existing volumes. | patch (README), deferred note |
| 4 | B, E | Changing a DB password after first start is undocumented | low | Init script runs only on an empty data directory. One README sentence fixes it. | patch |
| 5 | B, E, V | `SmokeIT` reads ports from the process environment, not `.env` | medium | `System.getenv` only; README invites changing ports in `.env`, after which the documented e2e command fails. | patch |
| 6 | B | `.env.example` says Grafana shows logs; logs are not exported | low | Only metrics and traces are configured; the story asks for those two. Comment corrected. | patch |
| 7 | B | OTLP property namespaces inconsistent between config and tests | false | Boot 4.1.2 metadata lists both `management.opentelemetry.tracing.export.otlp.endpoint` and `management.tracing.export.otlp.enabled`. | rejected |
| 8 | B | `PlatformIT` stops Kafka without dirtying the context | low | A later IT class in the module that reuses the cached context gets a dead broker. One annotation. | patch |
| 9 | B | JSON-log test checks one line only | low | A non-JSON line elsewhere on stdout would pass. Asserting every captured line is a small change. | patch |
| 10 | B | Classes outside the five layer packages escape every layer rule | medium | `consideringOnlyDependenciesInLayers` with optional layers leaves a new `util` package unconstrained; Story 1.2 onwards adds classes. | patch |
| 11 | B, E | Clock rule misses method references, `InstantSource.system()`, `new GregorianCalendar(TimeZone)` | medium | `callMethodWhere` sees calls only; `Instant::now` in `domain` passes. `System.nanoTime` is not a wall-clock read and stays allowed. | patch |
| 12 | B | `domain` javadoc says "no framework imports"; rule denies a list | low | The spine table says the same of `domain`; a rule that `domain` uses nothing from `org.springframework..` is a direct addition. | patch |
| 13 | B | AD-1 (no dependency on another service module) not enforced by a rule | low | True today by inspection of the poms; another service's classes cannot be on the classpath without a visible pom edit. Enforcer configuration is added complexity. | rejected |
| 14 | B | Kafka healthcheck starts a JVM with the broker's heap options on every probe | low | The script inherits `KAFKA_HEAP_OPTS` (`-Xms256m`) inside a 768 MB container. Overriding the heap in the probe command is a direct correction. | patch |
| 15 | B | Memory headroom thin; compose header and README disagree | false | Observed 225-250 MiB of 384; "8 GB host" and "about 6 GB available to Docker" describe the same 5.2 GB of limits. | rejected |
| 16 | B | No `stop_grace_period` beside graceful shutdown | low | Compose kills after 10 s, Spring's graceful phase allows 30 s. One line in the shared anchor. | patch |
| 17 | B | `Admin.create` is eager and bypasses `spring.kafka.*` | low | An unresolvable host fails start-up loudly, and compose restarts the container; no security properties exist yet. Lazy creation adds complexity. | rejected |
| 18 | B | `REVOKE ALL ON DATABASE` removes TEMP; roles can connect to `postgres` | low | No service uses temporary tables; AD-2 asks only for schema isolation, which is tested. | rejected |
| 19 | B | CI: no `pull_request` trigger, no report upload, no BuildKit cache, tags not digests, image jars rebuilt | low | Single-author repository pushing branches; none blocks the story's CI criterion. Each fix adds workflow surface. | rejected |
| 20 | B | Maven wrapper has no `distributionSha256Sum` | low | True; Apache publishes SHA-512 only, so adding the value needs a separate verification step. | rejected |
| 21 | B | gitleaks allowlist added before its target exists | false | The story's criterion requires the entry to be reserved now; narrowing it to the realm file belongs to Story 1.7. | rejected |
| 22 | B | `KC_HOSTNAME` fixed with no backchannel setting | false | AD-10 and SPIKE-02 result 2: services fetch keys from `jwk-set-uri` in-network and compare the issuer as a string; no backchannel needed. | rejected |
| 23 | B | Test and config copied per service with no drift guard | false | Frozen constraint: services share no code and the copies are intended (AD-1). | rejected |
| 24 | B | README build steps differ from CI; `demo` profile undefined | low | README reruns unit tests where CI passes `-DskipUnitTests=true`; one-line correction. The `demo` profile is activated by epic decision and gains content in later stories. | patch (README) |
| 25 | E | `txagg.kafka.health-timeout` zero, negative or unitless | low | Operator misconfiguration that fails loudly or reports DOWN; a guard adds a branch for a state not shown reachable. | rejected |
| 26 | E | Floating-point rule ignores constructor calls (`new BigDecimal(0.1)`) | medium | Only `getMethodCallsFromSelf` is walked; a double literal feeding money in `domain` passes. | patch |
| 27 | E | `-DskipTests` no longer skips unit tests | low | The explicit `<skipTests>${skipUnitTests}</skipTests>` overrides the user property. Direct correction in the root pom. | patch |
| 28 | E | `TXAGG_E2E_HOST` set but blank | low | Unlikely; the request fails loudly. | rejected |
| 29 | E | PostgreSQL healthy without roles after a kill during init | low | Needs a kill inside a sub-second window on first start; `down -v` recovers. Extra healthcheck logic not justified. | rejected |
| 30 | E | Plain `docker compose up` runs stale images after a source change | low | True for developers, not for a clean clone. One README sentence. | patch |
| 31 | V | Registry `BACKWARD` rule and broker auto-creation are checked by nothing automated | medium | Filed evidence: only the two compose lines mention them; removing either leaves CI green. | patch |
| 32 | V | Missing-variable failure of compose is never exercised | medium | Filed evidence: CI always copies `.env` first; a password default could ship with CI green, against a frozen constraint. | patch |
| 33 | V | Database membership of the readiness group is unpinned | medium | Filed evidence: no test stops PostgreSQL or inspects the group; dropping `db` passes everything. | patch |
| 34 | V | Clock rule: four of five detection branches have no separate fixture | medium | Filed evidence: one fixture holds two mechanisms behind one assertion; `Clock.system*` and `Calendar` have none. | patch |
| 35 | V | Layer rule: `adapter.in` and `contracts` restrictions, and eight library packages, have no violating fixture | medium | Filed evidence: fixtures cover four packages and four edges. JPA and Resilience4j are on no classpath yet, so those two stay unproven. | patch |
| 36 | V | OTLP export has no automated observation | medium | Filed evidence and disposition: export is switched off in tests; confirmed by hand against Tempo and Prometheus in this story. | defer |

## Design Notes

- Host ports, each a variable: `query-api` 8080, `ingestion-service` 8081, Keycloak 8180, Grafana 3000. Other containers stay inside the network until a story needs them.
- Memory on an 8 GB Docker host: JVM containers 384 MB with `-XX:MaxRAMPercentage=70`; infrastructure limits sized so the total stays near 5 GB.
- Exposing only the `health` endpoint still serves `/actuator/health` itself; the implementation must make liveness and readiness the only paths that answer, and confirm it in `PlatformIT`.
- Property names for structured logging and OTLP export changed across Boot versions: confirm against Boot 4.1 documentation, do not rely on memory.
- The implementation agent does not commit or push. The orchestrating session pushes the story branch and watches the Actions run after review; the agent validates the workflow by running its commands locally.
- CI stages for contract and API tests are present but empty until Stories 1.4 and 1.7.

## Verification

**Commands** (with `JAVA_HOME` set to Temurin 25):
- `./mvnw -B verify` -- expected: unit, ArchUnit and `PlatformIT` pass in all modules
- `cp .env.example .env && docker compose up --build --wait` -- expected: exit 0, nine healthy containers
- `./mvnw -B -Pe2e -pl e2e-tests verify` -- expected: smoke test passes against the running stack
- `docker compose exec` checks of registry rules, broker `auto.create.topics.enable`, role privileges with `psql`
- `docker compose stop kafka`, then readiness and liveness of each service -- expected: 503 and 200
- `docker run --rm -v "$PWD:/repo" zricethezav/gitleaks detect --source /repo` -- expected: no leaks
- `gh run watch` after pushing the story branch -- expected: workflow green

**Manual checks:**
- A log line from each service is one JSON object; traces and metrics appear in Grafana at port 3000.
