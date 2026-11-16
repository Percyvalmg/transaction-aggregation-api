# Stack

Prescribed technology for SPEC-transaction-aggregation-api. Versions were verified on 2026-11-16 and match the Stack table of the architecture spine, which is the authority if the two differ.

## Application

| Concern | Choice | Version |
|---|---|---|
| Language | Java (Temurin) | 25 |
| Framework | Spring Boot | 4.1.2 |
| Build | Maven (wrapper) | 3.9.16 |
| Database | PostgreSQL: one schema per service (canonical store and outbox, categoriser reference data, read model) | 18.7 |
| Migrations | Flyway, with its PostgreSQL module | 12.4.0 (Boot-managed) |
| Messaging | Apache Kafka in KRaft mode | 4.2.2 |
| Kafka client | Spring for Apache Kafka | 4.1.2 (Boot-managed) |
| Event schema | Apache Avro; versioned JSON as unused fallback | 1.12.2 |
| Schema registry | Apicurio Registry and its Avro serializer | 3.3.4 |
| Adapter resilience | Resilience4j, Spring Boot 4 starter | 2.4.0 |
| API security | OAuth2 resource server (Spring Security) | Boot-managed |
| Identity provider (local) | Keycloak, in compose | 26.8.2 |
| API description | springdoc-openapi | 3.2.0 |
| Observability | OpenTelemetry (Spring Boot starter) | Boot-managed |
| Observability backend (local) | `grafana/otel-lgtm`, in compose | 0.41.0 |
| Data access | Spring `JdbcClient`; no JPA | Boot-managed |
| Architecture tests | ArchUnit | 1.5.1 |
| Integration tests | Testcontainers | 2.0.5 |
| CI | GitHub Actions: build, test, image build | |
| Packaging | One multi-stage Dockerfile; `docker compose up` starts everything | |

## Kafka settings

| Setting | Production | Applies locally |
|---|---|---|
| Replication factor | 3 | No (assumed single broker) |
| `min.insync.replicas` | 2 | No (assumed single broker) |
| Producer `acks` | `all` | Yes |
| Idempotent producer | enabled | Yes |

## Source adapter resilience

Per adapter, isolated from the others: circuit breaker, bulkhead, client timeouts. Retries only where the call is safe to repeat.

## AWS target (described only)

| Local | AWS |
|---|---|
| Kafka (KRaft) | MSK |
| PostgreSQL | RDS |
| Application containers | ECS, one service per deployable |
| Two public ports | Application Load Balancer routing `/syncs` to ingestion and other paths to the query API |

Documented in the design. Not deployed. Terraform is a stretch item.
