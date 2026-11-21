# 0015. One overall sync status from the per-source outcomes

- Status: accepted
- Date: 2026-11-16

## Context

`POST /syncs` runs the ingestion unit once per source for the calling customer, and each source is isolated from the others ([ADR 0010](0010-ingestion-is-scoped-to-one-source-and-one-customer.md)), so the four sources can end differently: some read to the end, some fail. `GET /syncs/{id}` reports a status per source, but a client also needs one answer to "is my data up to date", and the cooldown between syncs needs a rule for when a sync counts as finished. A sync also is not useful until the transactions it stored have been published, since that is when they reach `query-api`.

## Decision

Each source has a status of `IN_PROGRESS`, `DONE` or `FAILED`, and a failed source carries a `failureReason` code (`SOURCE_UNAVAILABLE`, `TIMEOUT` or `REJECTED`) with no free text. The one exception is a source failed by start-up recovery (below), which has no reason. The overall status is derived from them:

| Overall | When |
|---|---|
| `IN_PROGRESS` | A source is still running, or the outbox rows stored by its `DONE` sources are not all published yet |
| `COMPLETE` | Every source is `DONE` and their rows are published (or parked by the relay) |
| `PARTIAL` | At least one source is `DONE`, with its rows published (or parked), and at least one is `FAILED` |
| `FAILED` | Every source is `FAILED`, or the service restarted while the sync was in progress |

Complete means ingested and published, not categorised; the API description says so. The cooldown starts when a sync ends `COMPLETE` or `PARTIAL`; a `FAILED` sync starts none, so the customer can retry at once. At most one sync per customer is `IN_PROGRESS`, enforced by a unique partial index (`sync_job_one_in_flight_ux`).

A sync runs inside the instance that accepted it. When `ingestion-service` starts, it ends every sync still `IN_PROGRESS` as `FAILED`, since nothing runs them any more: its sources still `IN_PROGRESS` become `FAILED` with no `failureReason`, and sources already `DONE` keep that status and their data. A client that sees `FAILED` therefore reads the per-source entries to find out what arrived.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Per-source statuses only, no overall status | Nothing to derive. Rejected because every client would have to implement the same derivation, and the cooldown would still need a rule for when a sync is over. |
| Two outcomes: `COMPLETE` only when every source succeeds, otherwise `FAILED` | Simpler to read. Rejected because one failing source would report a sync as failed when the other sources' data did arrive, which hides the isolation the design provides. |
| Complete when categorised | Matches what a customer finally sees. Rejected because the categoriser is a separate service that may be down by design ([ADR 0012](0012-transactions-are-visible-before-they-are-categorised.md)); ingestion cannot know when categorisation finishes without reading another service's state. |

## Consequences

- A client polls one field and stops when it is no longer `IN_PROGRESS`; the per-source entries say what to retry.
- `PARTIAL` shows source isolation in the API: a failed source does not hide the others' data.
- A source whose cursor another unit holds is reported `IN_PROGRESS` while the sync waits for it, and `FAILED` with `TIMEOUT` after `txagg.sync.source-wait`.
- Cost: completion depends on the outbox relay, so a sync waits for publication as well as for the sources. A row the relay parks after repeated failures no longer holds a sync back, so `COMPLETE` does not guarantee that a parked row reached `query-api`.
