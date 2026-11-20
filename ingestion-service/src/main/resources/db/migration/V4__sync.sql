-- On-demand sync (AD-11): one row per sync a customer requested, and one per source of each sync.
-- Rows are kept: there is no clean-up and no list of a customer's syncs.

create table sync_job (
    id           uuid        primary key,
    customer_id  uuid        not null,
    -- IN_PROGRESS until every source has ended and the rows of its DONE sources are published.
    status       text        not null,
    requested_at timestamptz not null,
    -- When it ended; null while IN_PROGRESS.
    completed_at timestamptz,
    constraint sync_job_status_ck check (status in ('IN_PROGRESS', 'COMPLETE', 'PARTIAL', 'FAILED')),
    constraint sync_job_completed_ck check ((status = 'IN_PROGRESS') = (completed_at is null))
);

-- The completion check reads the syncs still in progress.
create index sync_job_in_progress_ix on sync_job (requested_at) where status = 'IN_PROGRESS';

create table sync_source_status (
    sync_id        uuid   not null,
    source         text   not null,
    status         text   not null,
    -- A code only, set when the source FAILED; null too for a source failed by a restart.
    failure_reason text,
    -- The highest id of the outbox rows the source's unit wrote; 0 when none. The sync is complete
    -- once the relay has published past the highest of its DONE sources.
    last_outbox_id bigint not null default 0,
    constraint sync_source_status_pk primary key (sync_id, source),
    constraint sync_source_status_sync_fk foreign key (sync_id) references sync_job (id),
    constraint sync_source_status_source_ck check (source in ('CARD', 'EFT', 'CASH_VOUCHER', 'POS')),
    constraint sync_source_status_status_ck check (status in ('IN_PROGRESS', 'DONE', 'FAILED')),
    constraint sync_source_status_reason_ck check (
        failure_reason is null
        or (status = 'FAILED' and failure_reason in ('SOURCE_UNAVAILABLE', 'TIMEOUT', 'REJECTED'))),
    constraint sync_source_status_outbox_ck check (last_outbox_id >= 0)
);
