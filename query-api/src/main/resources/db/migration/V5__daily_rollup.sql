-- Daily rollups (Story 4.1, AD-9): the sum of the amounts of one customer's transactions per business
-- date, currency, source, direction and category. A transaction awaiting categorisation counts under
-- the marker '(pending)', which is not a category: no taxonomy code can take that form. Written only
-- by the ApplyTransition use case, in the database transaction of the read-model row it follows. A key
-- whose amount falls to zero is deleted, so a row exists exactly for a key that has transactions.
-- Aggregate endpoints read this table only, never read_transaction. A rollup is a sum of numeric(19,4)
-- amounts, so it holds more integer digits than any one of them: 38 leaves room for any realistic count.
create table daily_rollup (
    customer_id   uuid          not null,
    business_date date          not null,
    currency      char(3)       not null,
    source        text          not null,
    direction     text          not null,
    category_code text          not null,
    amount        numeric(38,4) not null,
    constraint daily_rollup_pk
        primary key (customer_id, business_date, currency, source, direction, category_code),
    constraint daily_rollup_amount_ck check (amount >= 0)
);

-- The transactions already in the read model, grouped by their stored business date. The lock keeps
-- a writer still running on the previous version from adding a row between the copy and the commit.
lock table read_transaction in share mode;

insert into daily_rollup (customer_id, business_date, currency, source, direction, category_code, amount)
select customer_id, business_date, currency, source, direction, coalesce(category_code, '(pending)'), sum(amount)
  from read_transaction
 group by customer_id, business_date, currency, source, direction, coalesce(category_code, '(pending)');
