-- The ingestion store (AD-2, AD-3): registered customers, one cursor per (source, customer) and the
-- canonical transactions. Core migrations hold no demo data; the demo profile seeds the registry
-- from its own Flyway location.

-- The customers whose sources are polled.
create table customer_registry (
    customer_id   uuid        primary key,
    registered_at timestamptz not null default now()
);

-- One row per (source, customer), inserted on first use. "cursor" is opaque to the store and only
-- moves forward; null means "from the beginning". A unit of work claims the row with a lease:
-- locked_until is when the lease expires, lease_holder the unit that holds it.
create table source_cursor (
    source       text        not null,
    customer_id  uuid        not null,
    cursor       text,
    locked_until timestamptz,
    lease_holder uuid,
    constraint source_cursor_pk primary key (source, customer_id),
    constraint source_cursor_source_ck check (source in ('CARD', 'EFT', 'CASH_VOUCHER', 'POS')),
    constraint source_cursor_lease_ck check ((locked_until is null) = (lease_holder is null))
);

-- One row per source record, whatever the number of fetches. Rows are inserted once and never
-- updated: the id generated at first insert never changes.
create table canonical_transaction (
    id              uuid          primary key,
    source          text          not null,
    source_txn_id   text          not null,
    customer_id     uuid          not null,
    amount          numeric(19,4) not null,
    currency        char(3)       not null,
    direction       text          not null,
    transacted_at   timestamptz   not null,
    description     text          not null,
    mcc             char(4),
    masked_card_ref text,
    ingested_at     timestamptz   not null,
    constraint canonical_transaction_source_txn_uk unique (source, source_txn_id),
    constraint canonical_transaction_source_ck check (source in ('CARD', 'EFT', 'CASH_VOUCHER', 'POS')),
    constraint canonical_transaction_amount_ck check (amount > 0),
    constraint canonical_transaction_currency_ck check (currency ~ '^[A-Z]{3}$'),
    constraint canonical_transaction_direction_ck check (direction in ('CREDIT', 'DEBIT')),
    constraint canonical_transaction_mcc_ck check (mcc ~ '^[0-9]{4}$'),
    constraint canonical_transaction_masked_card_ref_ck check (masked_card_ref ~ '^\*{4}[0-9]{4}$')
);
