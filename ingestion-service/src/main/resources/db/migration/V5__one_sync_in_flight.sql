-- One sync in flight per customer (AD-11), enforced by the database rather than by any lock in the
-- application: a second sync in flight for a customer is refused by the unique index below.

-- A database of Story 6.1 may hold more than one sync in flight for a customer. All but the newest
-- of each customer's are failed first, as a restart fails them, so the index can be built: the
-- sync ends now, and its sources still running end with no failure reason.
with superseded as (
    update sync_job j
       set status = 'FAILED', completed_at = now()
     where j.status = 'IN_PROGRESS'
       and exists (select 1 from sync_job newer
                    where newer.customer_id = j.customer_id and newer.status = j.status
                      and (newer.requested_at, newer.id) > (j.requested_at, j.id))
    returning j.id
)
update sync_source_status s
   set status = 'FAILED'
  from superseded
 where s.sync_id = superseded.id and s.status <> 'DONE' and s.failure_reason is null;

create unique index sync_job_one_in_flight_ux on sync_job (customer_id) where status = 'IN_PROGRESS';

-- A request for a sync reads the customer's last sync: the one in flight, else the one that ended
-- last, whose end may start the cooldown.
create index sync_job_customer_last_ix on sync_job (customer_id, completed_at desc nulls first);
