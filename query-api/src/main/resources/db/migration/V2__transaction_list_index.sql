-- The transaction list (Story 1.7): one customer's rows newest first, by keyset on
-- (transacted_at, transaction_id), both descending.
create index read_transaction_customer_list_idx
    on read_transaction (customer_id, transacted_at desc, transaction_id desc);
