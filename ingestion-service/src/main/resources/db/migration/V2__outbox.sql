-- The outbox (AD-4): one row per newly stored canonical transaction, written in the same local
-- transaction as the transaction row and the cursor advance. It holds the event's identity, not a
-- payload: canonical transactions are immutable, so the relay joins them and builds the same event
-- every time it sends one.
create table outbox (
    id             bigint      generated always as identity primary key,
    -- eventId of the TransactionIngested event; a resend carries the same one.
    event_id       uuid        not null,
    transaction_id uuid        not null,
    -- occurredAt of the event: when the page holding the transaction was stored.
    occurred_at    timestamptz not null,
    -- W3C trace context of the ingest span, sent as the record's traceparent header; null when
    -- the page was stored outside a span.
    traceparent    text,
    -- Set by the relay once the broker acknowledged the event; null means pending.
    published_at   timestamptz,
    constraint outbox_event_id_uk unique (event_id),
    -- One event per stored transaction; also the index of the foreign key.
    constraint outbox_transaction_uk unique (transaction_id),
    constraint outbox_transaction_fk foreign key (transaction_id) references canonical_transaction (id),
    constraint outbox_traceparent_ck check (traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$')
);

-- The relay reads pending rows in id order.
create index outbox_pending_ix on outbox (id) where published_at is null;

-- Transactions stored before this migration get their pending row too, oldest first, so they are
-- published like every other; they were stored outside any span this table recorded.
insert into outbox (event_id, transaction_id, occurred_at)
select gen_random_uuid(), id, ingested_at from canonical_transaction order by ingested_at asc, id asc;
