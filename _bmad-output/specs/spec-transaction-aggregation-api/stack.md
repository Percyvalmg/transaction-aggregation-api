# Stack

Prescribed technology for SPEC-transaction-aggregation-api. Anything not listed is an architecture decision.

## Application

| Concern | Choice |
|---|---|
| Language | Java 25 |
| Framework | Spring Boot 4.1 |
| Build | Maven |
| Database | PostgreSQL (canonical store, outbox, read model) |
| Messaging | Apache Kafka in KRaft mode |
| Event schema | Avro with a schema registry; versioned JSON as fallback |
| API security | OAuth2 resource server |
| Identity provider (local) | Keycloak, in compose |
| Integration tests | Testcontainers |
| CI | GitHub Actions: build, test, image build |
| Packaging | Dockerfile; `docker compose up` starts everything |

## Kafka settings

| Setting | Production | Applies locally |
|---|---|---|
| Replication factor | 3 | No (assumed single broker) |
| `min.insync.replicas` | 2 | No (assumed single broker) |
| Producer `acks` | `all` | Yes |
| Idempotent producer | enabled | Yes |

## Source adapter resilience

Per adapter, isolated from the others: circuit breaker, bulkhead, timeouts. Retries only where the call is safe to repeat.

## AWS target (described only)

| Local | AWS |
|---|---|
| Kafka (KRaft) | MSK |
| PostgreSQL | RDS |
| Application containers | ECS |

Documented in the design. Not deployed. Terraform is a stretch item.
