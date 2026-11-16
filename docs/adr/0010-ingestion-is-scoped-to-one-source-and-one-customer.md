# 0010. Ingestion is scoped to one source and one customer

- Status: accepted
- Date: 2026-11-16

## Context

Ingestion runs on a schedule and on a customer's request. The on-demand sync must reuse the scheduled path and report progress per source.

## Decision

The unit of work is one fetch: one source, for one customer, from that pair's cursor. Cursors are stored per source and customer. The scheduler runs that unit for every customer; a sync runs it for the caller across the four sources. A unit claims its cursor row with a lease (`locked_until`) that outlives the per-page commits and expires after a crash, and the cursor follows the source's arrival order and only moves forward.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| One global cursor per source | Fewer calls to the sources. Rejected because a sync for one customer would either fetch for everyone or need a second code path, and one bad record could stall the feed for every customer. |

## Consequences

- Sync is fast, its per-source status is accurate, and a failure is contained to one customer and one source.
- Late-arriving records are still fetched, because the cursor follows arrival order, not transaction time.
- Cost: the number of calls is the number of customers multiplied by the number of sources. At bank scale the scheduler would need prioritisation, which is outside this build.
