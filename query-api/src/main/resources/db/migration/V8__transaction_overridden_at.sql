-- The customer's category override (Story 5.4, AD-7): when the customer last chose the category of
-- a transaction. The override itself is the row's category_code with status OVERRIDDEN; there is
-- no history. Set exactly when the status is OVERRIDDEN, which ReadTransaction checks before any
-- write. Nullable, so existing rows and inserts that do not name it are unaffected.
alter table read_transaction add column overridden_at timestamptz;
