-- The outbox gauges count parked rows on every metric export. Published rows stay in the table, so
-- without an index of their own that count would scan it; parked rows are few.
create index outbox_parked_ix on outbox (id) where failed_at is not null;
