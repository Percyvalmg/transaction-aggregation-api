-- A row the broker can never accept (too large, invalid) or that cannot be built into an event
-- would fail every batch it heads and stall every row behind it. The relay counts such
-- row-specific failures in "attempts" and parks the row once they reach
-- txagg.outbox.max-attempts: "failed_at" is set and the relay no longer selects it. Broker and
-- registry outages fail the whole batch and count nothing.
--
-- To publish a parked row again once its cause is fixed:
--   update ingestion.outbox set attempts = 0, failed_at = null where id = <id>;
alter table outbox
    add column attempts  integer     not null default 0,
    add column failed_at timestamptz,
    add constraint outbox_attempts_ck check (attempts >= 0),
    add constraint outbox_parked_ck check (failed_at is null or published_at is null);

-- The relay reads pending rows that are not parked, in id order.
drop index outbox_pending_ix;
create index outbox_pending_ix on outbox (id) where published_at is null and failed_at is null;
