-- The read model (AD-6, AD-7, AD-9): one row per ingested transaction, written only by the
-- ApplyTransition use case. business_date is computed by the service's BusinessDate function in
-- txagg.business-zone, never by SQL. Indexes for listing arrive with the endpoint that needs them.
create table read_transaction (
    transaction_id        uuid          primary key,
    customer_id           uuid          not null,
    source                text          not null,
    source_txn_id         text          not null,
    amount                numeric(19,4) not null,
    currency              char(3)       not null,
    direction             text          not null,
    transacted_at         timestamptz   not null,
    business_date         date          not null,
    description           text          not null,
    mcc                   char(4),       -- merchant category code (ISO 18245); card only
    masked_card_ref       text,
    category_code         text,
    categorisation_status text          not null,
    ruleset_version       integer,
    constraint read_transaction_source_ck check (source in ('CARD', 'EFT', 'CASH_VOUCHER', 'POS')),
    constraint read_transaction_amount_ck check (amount > 0),
    constraint read_transaction_currency_ck check (currency ~ '^[A-Z]{3}$'),
    constraint read_transaction_direction_ck check (direction in ('CREDIT', 'DEBIT')),
    constraint read_transaction_mcc_ck check (mcc ~ '^[0-9]{4}$'),
    constraint read_transaction_masked_card_ref_ck check (masked_card_ref ~ '^\*{4}[0-9]{4}$'),
    constraint read_transaction_status_ck
        check (categorisation_status in ('PENDING', 'CATEGORISED', 'OVERRIDDEN')),
    -- Awaiting categorisation means no category, never an "Uncategorised" one (FR18).
    constraint read_transaction_pending_category_ck
        check ((categorisation_status = 'PENDING') = (category_code is null))
);
