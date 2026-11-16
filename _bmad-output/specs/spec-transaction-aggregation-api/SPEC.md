---
id: SPEC-transaction-aggregation-api
companions:
  - stack.md
  - category-taxonomy.md
  - architecture-diagrams.md
sources:
  - ../../../docs/brief.md
---

> **Canonical contract.** This SPEC and the files in `companions:` are the complete, preservation-validated contract for what to build, test, and validate. Source documents listed in frontmatter are for traceability — consult them only if you need narrative rationale or prose color this contract intentionally omits.

# Transaction Aggregation API

## Why

A mandate: the take-home assessment for Capitec Bank, Software Engineer III (Backend), invited 2026-11-10. The brief is to build a system that aggregates customer financial transaction data from multiple mock data sources, categorises the transactions, and exposes an extensive API for retrieving aggregated information. The submission is treated as the only evidence of skill level and is followed by an interview on the solution plus design and architecture questions, so it must read as production-grade real-world work, not a demo. The customers modelled are small businesses and entrepreneurs, the segment the hiring unit serves.

## Capabilities

- **CAP-1**
  - **intent:** The system provides four mock transaction sources — card, EFT and bank transfer, cash voucher, merchant point-of-sale — each behaving like a real downstream system with its own format, pagination, latency and failures.
  - **success:** Each mock runs under `docker compose up`, serves a payload shape and pagination scheme distinct from the others, and can be made to exhibit latency and failures that tests exercise.
- **CAP-2**
  - **intent:** The system ingests from each source independently, so a slow or failing source does not stop or degrade ingestion from the others.
  - **success:** With one mock forced to fail or hang, transactions from the remaining sources continue to be ingested and served, and the failing source recovers without manual intervention once healthy.
- **CAP-3**
  - **intent:** The system normalises every source record into one canonical transaction, deduplicates, and ingests idempotently.
  - **success:** Re-ingesting the same source data any number of times leaves exactly one canonical transaction per source transaction, each carrying its originating source.
- **CAP-4**
  - **intent:** Ingestion runs by scheduled polling per source, and a customer can trigger an on-demand sync of their own data and follow its progress per source.
  - **success:** New mock transactions appear without any request being made; a sync request returns immediately with a sync the customer can query for overall and per-source status, and makes new transactions appear ahead of the next scheduled poll; a request while a sync is running returns that same sync; a request inside the cooldown is refused with the time to retry.
- **CAP-5**
  - **intent:** Stored transactions and published transaction events cannot drift apart.
  - **success:** With the broker unavailable during ingestion, or the service killed between store and publish, every stored transaction is still published once the system recovers and no event exists for a transaction that was not stored.
- **CAP-6**
  - **intent:** The system assigns each transaction a category from the fixed taxonomy in `category-taxonomy.md`, with unmatched transactions explicitly categorised as "uncategorised", and other categorisation strategies can be added without changing the pipeline.
  - **success:** A card transaction with a mapped merchant code and a non-card transaction matching a keyword rule receive the expected categories; a transaction matching nothing is returned as "uncategorised", never null; a second strategy can be registered in a test without modifying existing ones.
- **CAP-7**
  - **intent:** A customer can override the category of a single transaction of their own, and the override wins over rule-based categorisation.
  - **success:** After an override, the transaction and every aggregate that includes it reflect the chosen category, and re-categorisation does not revert it.
- **CAP-8**
  - **intent:** A customer can retrieve their transactions with filters, search and pagination.
  - **success:** API tests show filtered, searched and paginated requests return exactly the matching transactions in a stable order.
- **CAP-9**
  - **intent:** A customer can retrieve aggregates of their transactions: spend by category and category group, by period, by source, and cash flow.
  - **success:** For a known seeded data set each aggregate endpoint returns the hand-computed totals; transfers are absent from spend totals; a transaction at 01:00 Johannesburg time counts toward that Johannesburg date; a transaction arriving late for a past day changes that day's totals on the next read.
- **CAP-10**
  - **intent:** Only authenticated callers can use the API, and a customer can see only their own data.
  - **success:** A request without a valid token is rejected with 401; a valid token for customer A can never read or modify customer B's transactions, aggregates or overrides.
- **CAP-11**
  - **intent:** An operator can observe the system through structured logs, metrics, health checks and tracing across the pipeline.
  - **success:** One transaction can be followed by a single trace from source fetch through publication and categorisation to the read model; health endpoints report dependency state; metrics expose per-source ingestion outcomes; logs and traces contain no names, account numbers or transaction descriptions.
- **CAP-12**
  - **intent:** A reviewer can build, run and test the project from the README, starting the whole system with one command.
  - **success:** On a clean machine with Docker, `docker compose up` brings up the full system and an authenticated API call from the README returns categorised transactions; the README's build and test commands pass.

## Constraints

- Architecture is event-driven ingestion feeding a query-optimised PostgreSQL read model behind a REST API; categorisation is a consumer of the transaction event stream, not inline with ingestion. See `architecture-diagrams.md`.
- Store-and-publish uses a transactional outbox in PostgreSQL feeding Kafka.
- One adapter per source, isolated from the others: circuit breaker, bulkhead, timeouts, and retries only where safe.
- Stack is Java 25, Spring Boot 4.1, Maven. Versions, infrastructure, messaging settings and the AWS target are in `stack.md`.
- Events are Avro with a schema registry; versioned JSON is the fallback.
- Production Kafka settings: replication factor 3, min ISR 2, `acks=all`, idempotent producer.
- Categorisation precedence: customer override on the transaction, then MCC mapping for card transactions or keyword rules for other sources, then "uncategorised".
- The taxonomy is fixed, two-level (group, category) and oriented to small-business bookkeeping; it is seeded as reference data with stable codes, not a Java enum. Transfers are excluded from spend totals.
- The data model is customer-agnostic: no branching on customer type.
- Money is `BigDecimal` plus ISO currency code, ZAR default; no floating point.
- Timestamps are stored in UTC and displayed in Africa/Johannesburg.
- Aggregates are served from daily rollups, recomputed when late data arrives. A rollup day is the Africa/Johannesburg business date (zone configurable), not the UTC day.
- On-demand sync is asynchronous: `POST /syncs` returns `202` with `Location: /syncs/{id}`; `GET /syncs/{id}` reports overall and per-source status. It is scoped to the calling customer and reuses the scheduled-polling ingestion path.
- At most one in-flight sync per customer. After a sync completes a per-customer cooldown applies (default 60 seconds, configurable); requests inside it get `429` with `Retry-After`.
- Sync status "complete" means ingested and published, not necessarily categorised; the API docs say so.
- API is an OAuth2 resource server; Keycloak runs in compose as the local identity provider.
- No secrets in the repository.
- No personal data in logs or traces: transaction and customer ids only.
- No full card numbers anywhere in the system; masked or tokenised references only. All data is synthetic.
- The docs carry a data-protection section: data is synthetic; POPIA applies in production; data minimisation; retention is policy-driven (financial records typically kept five years); encryption in transit and at rest on the AWS target; access limited to the owning customer.
- The design names per-customer merchant rules (an override that applies to a merchant's future transactions) as the next categorisation extension, slotted ahead of the global rules.
- The submission runs entirely locally, with a runnable Dockerfile that builds and runs the project; nothing may depend on a cloud account.
- Tests cover unit, integration (Testcontainers), contract tests between adapters and mock sources, and API tests.
- Documentation includes C4-style diagrams, ADRs for key decisions, an OpenAPI spec, and a README covering build, run and test.
- CI on GitHub Actions runs build, test and image build.
- The design names a fraud or rules engine as the next consumer of the categorised event stream.
- Delivered as a GitHub link by email. Build 2026-11-17 to 2026-11-27; submit by 2026-11-28; hard deadline 2026-12-01.

## Non-goals

- Real bank or third-party integrations; all sources are mocks.
- A UI.
- Deployment to a cloud account. The AWS target is described only.
- Terraform or other IaC, unless time remains after everything else is done.
- Building the fraud or rules engine.
- Push-based ingestion from sources.
- Customer-defined categories outside the fixed taxonomy.
- Per-customer merchant rules; an override changes one transaction only.
- Retention jobs, erasure or export endpoints, and field-level encryption; named as production work.

## Success signal

- A reviewer clones the repository, runs `docker compose up`, obtains a token from the local Keycloak, and within minutes reads categorised transactions and correct aggregates drawn from all four mock sources — then stops one mock and sees the others keep flowing.

## Assumptions

- The versioned JSON fallback applies only if Avro with a schema registry proves unworkable in the time-box; the two are not run in parallel.
- Compose runs a single Kafka broker (replication factor 1); replication factor 3 and min ISR 2 are production topic settings, documented. `acks=all` and the idempotent producer apply in every environment.
- No currency conversion: aggregates are computed and reported per currency.
- Customer identity comes from a token claim; the API never treats a caller-supplied customer id as authority.
- Cash flow means inflows, outflows and net per period.
