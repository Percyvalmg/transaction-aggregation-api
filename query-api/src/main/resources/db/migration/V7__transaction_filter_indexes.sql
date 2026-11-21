-- The transaction filters (Story 5.2), each index led by customer_id (AD-10). A business-date range
-- and a category are selective, so they get indexes; the category one is in keyset order, so a page
-- of one category is a pure index range scan. Source, direction, status and amount are applied
-- during the keyset scan of read_transaction_customer_list_idx; a group goes through the join to
-- category.
create index read_transaction_customer_business_date_idx
    on read_transaction (customer_id, business_date);

create index read_transaction_customer_category_idx
    on read_transaction (customer_id, category_code, transacted_at desc, transaction_id desc);
