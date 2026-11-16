---
id: SPEC-transaction-aggregation-api
companions:
  - stack.md
  - category-taxonomy.md
  - architecture-diagrams.md
  - ../../planning-artifacts/architecture/architecture-transaction-aggregation-api-2026-11-16/ARCHITECTURE-SPINE.md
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
  - **intent:** The system assigns each transaction a category from the fixed taxonomy in `category-taxonomy.md`; a transaction no rule matches is categorised as "Uncategorised"; a transaction not yet categorised is shown as awaiting categorisation; and other categorisation strategies can be added without changing the pipeline.
  - **success:** A card transaction with a mapped merchant code and a non-card transaction matching a keyword rule receive the expected categories; a transaction matching nothing is returned as "Uncategorised"; a transaction is visible as awaiting categorisation before its category arrives and is never shown as "Uncategorised" in that state; a second strategy can be registered in a test without modifying existing ones.
- **CAP-7**
  - **intent:** A customer can override the category of a single transaction of their own, including one awaiting categorisation, and the override wins over rule-based categorisation.
  - **success:** After an override, the transaction and every aggregate that includes it reflect the chosen category; neither re-categorisation nor a categorisation result arriving later reverts it; an override to a category outside the taxonomy is refused.
- **CAP-8**
  - **intent:** A customer can retrieve their transactions with filters, search and pagination, fetch a single transaction by id, and read the taxonomy.
  - **success:** API tests show filtered, searched and paginated requests return exactly the matching transactions in a stable order; the filters are date range, category, category group, source, direction, categorisation status and amount range; a transaction can be fetched by its id; the taxonomy endpoint returns every group and category with its code.
- **CAP-9**
  - **intent:** A customer can retrieve aggregates of their transactions: spend by category and category group, by period (day, week or month), by source, and cash flow per period.
  - **success:** For a known seeded data set each aggregate endpoint returns the hand-computed totals; transfers are absent from spend totals; amounts awaiting categorisation appear as a separate figure and in no category or group total; cash flow counts every transaction; a transaction at 01:00 Johannesburg time counts toward that Johannesburg date; a transaction arriving late for a past day changes that day's totals on the next read.
- **CAP-10**
  - **intent:** Only authenticated callers can use the API, and a customer can see only their own data.
  - **success:** A request without a valid token is rejected with 401 by every public endpoint; a valid token for customer A can never read or modify customer B's transactions, aggregates, overrides or syncs.
- **CAP-11**
  - **intent:** An operator can observe the system through structured logs, metrics, health checks and tracing across the pipeline.
  - **success:** One transaction can be followed by a single trace from source fetch through publication and categorisation to the read model; health endpoints report dependency state; metrics expose per-source ingestion outcomes; logs and traces contain no names, account numbers or transaction descriptions.
- **CAP-12**
  - **intent:** A reviewer can build, run and test the project from the README, starting the whole system with one command.
  - **success:** On a clean machine with Docker, `docker compose up` brings up the full system and an authenticated API call from the README returns transactions that are categorised or, briefly, awaiting categorisation; the README's build and test commands pass.

## Constraints

- The architecture is fixed by `ARCHITECTURE-SPINE.md`; its decisions `AD-1` to `AD-15` and conventions bind every story. Where this list and the spine overlap, the spine is the detail.
- Three deployable services — ingestion, categoriser, query API — plus one mock-sources application, sharing only Kafka events, so each can scale and fail independently.
- Event-driven ingestion feeds a query-optimised PostgreSQL read model behind a REST API. See `architecture-diagrams.md`.
- Store-and-publish uses a transactional outbox in PostgreSQL feeding Kafka.
- The categoriser is a consumer of the ingested event stream and publishes a categorised event; it never writes the read model. The query API is the only writer of the read model, rollups and overrides, and consumes both event streams.
- One adapter per source, isolated from the others: circuit breaker, bulkhead, timeouts, and retries only where safe.
- Stack is Java 25, Spring Boot 4.1, Maven. Versions, infrastructure, messaging settings and the AWS target are in `stack.md`.
- Events are Avro with a schema registry; versioned JSON is the unused fallback.
- Production Kafka settings: replication factor 3, min ISR 2, `acks=all`, idempotent producer.
- Categorisation precedence: customer override on the transaction, then MCC mapping for a transaction that carries a merchant category code or keyword rules for one that does not, then "Uncategorised". A code with no mapping is "Uncategorised"; it does not fall through to keywords. No rule branches on the source. The override is applied by the query API.
- The taxonomy is fixed, two-level (group, category) and oriented to small-business bookkeeping; it is seeded as reference data with stable codes, not a Java enum. Transfers are excluded from spend totals.
- The data model is customer-agnostic: no branching on customer type.
- Money is `BigDecimal` plus ISO currency code, ZAR default; no floating point.
- Timestamps are stored in UTC and displayed in Africa/Johannesburg.
- Aggregates are served from daily rollups, adjusted with every change to a transaction, so late data changes past days. A rollup day is the Africa/Johannesburg business date (zone configurable), not the UTC day.
- On-demand sync is asynchronous: `POST /syncs` returns `202` with `Location: /syncs/{id}`; `GET /syncs/{id}` reports overall and per-source status. It is scoped to the calling customer and reuses the scheduled-polling ingestion path.
- At most one in-flight sync per customer. After a sync completes a per-customer cooldown applies (default 60 seconds, configurable); requests inside it get `429` with `Retry-After`.
- Sync status "complete" means ingested and published, not necessarily categorised; the API docs say so. A sync's overall status is in progress, complete, partial (some sources done, some failed) or failed; the cooldown follows a complete or partial sync, not a failed one.
- The public API is served by two services: ingestion serves `/syncs`, the query API serves transactions, aggregates and overrides. Both are OAuth2 resource servers accepting the same tokens; Keycloak runs in compose as the local identity provider.
- Paths carry no version. The API version is the `API-Version` request header; a request without it gets version 1. Each endpoint has one live version in this build.
- Errors are RFC 9457 problem details, including authentication and authorisation failures.
- No secrets in the repository.
- No personal data in logs or traces: transaction and customer ids only.
- No full card numbers anywhere in the system; masked or tokenised references only. All data is synthetic.
- The docs carry a data-protection section: data is synthetic; POPIA applies in production; data minimisation; retention is policy-driven (financial records typically kept five years); encryption in transit and at rest on the AWS target; access limited to the owning customer.
- The design names per-customer merchant rules (an override that applies to a merchant's future transactions) as the next categorisation extension, slotted ahead of the global rules.
- The submission runs entirely locally, with a runnable Dockerfile that builds and runs the project; nothing may depend on a cloud account.
- Tests cover unit, integration (Testcontainers), contract tests between adapters and mock sources, API tests, and one end-to-end suite across the services.
- Documentation includes C4-style diagrams, ADRs for key decisions, one OpenAPI description per public service, and a README covering build, run and test.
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
- Removing an override.
- Corrections by a source to a transaction already ingested.
- Running more than one instance of the ingestion service.
- Retention jobs, erasure or export endpoints, and field-level encryption; named as production work.

## Success signal

- A reviewer clones the repository, runs `docker compose up`, obtains a token from the local Keycloak, and within minutes reads categorised transactions and correct aggregates drawn from all four mock sources — then stops one mock and sees the others keep flowing, and stops the categoriser and sees new transactions still appear as awaiting categorisation.

## Assumptions

- Compose runs a single Kafka broker (replication factor 1); replication factor 3 and min ISR 2 are production topic settings, documented. `acks=all` and the idempotent producer apply in every environment.
- No currency conversion: aggregates are computed and reported per currency.
- Customer identity comes from a token claim; the API never treats a caller-supplied customer id as authority.
- Cash flow means inflows, outflows and net per period.
- Sources issue transaction ids that are unique across all their customers.

## Open questions

- Three items remain in the spine's Open Questions table after the second spike, all about running under Docker Compose and the build order; each has a fallback and is settled by the first platform story.
- The epic and story breakdown is `../../planning-artifacts/epics.md`. Decisions taken while writing it on 2026-11-16 are reflected above.
